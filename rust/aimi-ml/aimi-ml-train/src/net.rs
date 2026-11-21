// Plugin ML AIMI - MTRDIAB
//! The f64 network of spec 2 step 10: `N -> 16 -> 8 -> 1`, LeakyReLU(0.01) on the two hidden
//! layers, linear output. Forward, backward, inverted dropout, global gradient clipping and
//! AdamW, all in f64, sequential, in a fixed order (spec 2 section 2, determinism).
//!
//! The LeakyReLU is the PRELU of the model file with one shared alpha (H-B):
//! `x >= 0 ? x : 0.01 * x`, the same test as the f32 kernel.

use aimi_ml_core::math::sqrt;
use aimi_ml_core::rng::SplitMix64;

pub const HIDDEN_1: usize = 16;
pub const HIDDEN_2: usize = 8;
pub const LEAKY_ALPHA: f64 = 0.01;
pub const INITIAL_BIAS: f64 = 0.01;
pub const DROPOUT: f64 = 0.10;

/// Fixed hyperparameters of spec 2 step 10. They are not in the configuration buffer: spec 2
/// says the table is the only one, and no other value exists.
pub mod hp {
    pub const MAX_EPOCHS: u32 = 300;
    pub const BATCH_SIZE: usize = 32;
    pub const BETA1: f64 = 0.9;
    pub const BETA2: f64 = 0.999;
    pub const EPSILON: f64 = 1e-8;
    pub const LR_START: f64 = 0.001;
    pub const LR_END: f64 = 0.0001;
    pub const MAE_WEIGHT: f64 = 0.3;
    pub const MSE_WEIGHT: f64 = 0.7;
    pub const PATIENCE: u32 = 15;
    pub const WEIGHT_DECAY: f64 = 0.01;
    pub const GRAD_CLIP_NORM: f64 = 1.0;
}

/// One dense layer inside the flat parameter vector: `W[o][i]` (o major) at `w`, biases at `b`.
#[derive(Debug, Clone, Copy)]
struct Layer {
    in_dim: usize,
    out_dim: usize,
    w: usize,
    b: usize,
}

/// The network. All parameters live in one vector, layer by layer: weights then biases.
#[derive(Debug, Clone, PartialEq)]
pub struct Net {
    pub n: usize,
    pub params: Vec<f64>,
}

fn layers(n: usize) -> [Layer; 3] {
    let l1 = Layer { in_dim: n, out_dim: HIDDEN_1, w: 0, b: n * HIDDEN_1 };
    let l2_w = l1.b + HIDDEN_1;
    let l2 = Layer { in_dim: HIDDEN_1, out_dim: HIDDEN_2, w: l2_w, b: l2_w + HIDDEN_1 * HIDDEN_2 };
    let l3_w = l2.b + HIDDEN_2;
    let l3 = Layer { in_dim: HIDDEN_2, out_dim: 1, w: l3_w, b: l3_w + HIDDEN_2 };
    [l1, l2, l3]
}

/// Number of parameters: `16 N + 161` (spec 2 step 10).
pub const fn param_count(n: usize) -> usize {
    (HIDDEN_1 * n + HIDDEN_1) + (HIDDEN_2 * HIDDEN_1 + HIDDEN_2) + (HIDDEN_2 + 1)
}

#[inline]
fn leaky(x: f64) -> f64 {
    if x >= 0.0 {
        x
    } else {
        LEAKY_ALPHA * x
    }
}

#[inline]
fn leaky_slope(pre: f64) -> f64 {
    if pre >= 0.0 {
        1.0
    } else {
        LEAKY_ALPHA
    }
}

/// Values kept by a training forward for the backward pass.
struct Trace {
    pre1: [f64; HIDDEN_1],
    out1: [f64; HIDDEN_1], // after activation and dropout
    mask1: [f64; HIDDEN_1],
    pre2: [f64; HIDDEN_2],
    out2: [f64; HIDDEN_2],
    mask2: [f64; HIDDEN_2],
}

impl Net {
    /// He uniform initialisation `±sqrt(2 / fan_in)`, layer by layer, weights in `W[o][i]`
    /// order, from the trainer stream. Biases 0.01; the output bias is the mean of the train
    /// labels (spec 2 step 10).
    pub fn init(n: usize, rng: &mut SplitMix64, output_bias: f64) -> Net {
        let mut params = vec![0.0; param_count(n)];
        for l in layers(n) {
            let bound = sqrt(2.0 / l.in_dim as f64);
            for p in &mut params[l.w..l.w + l.in_dim * l.out_dim] {
                *p = (2.0 * rng.next_f64() - 1.0) * bound;
            }
            for p in &mut params[l.b..l.b + l.out_dim] {
                *p = INITIAL_BIAS;
            }
        }
        let last = layers(n)[2];
        params[last.b] = output_bias;
        Net { n, params }
    }

    /// True for a weight, false for a bias (weight decay is for weights only).
    pub fn decay_mask(n: usize) -> Vec<bool> {
        let mut mask = vec![false; param_count(n)];
        for l in layers(n) {
            for m in &mut mask[l.w..l.w + l.in_dim * l.out_dim] {
                *m = true;
            }
        }
        mask
    }

    /// Plain forward, no dropout (validation, metrics).
    pub fn forward(&self, z: &[f64]) -> f64 {
        let [l1, l2, l3] = layers(self.n);
        let p = &self.params;
        let mut h1 = [0.0; HIDDEN_1];
        for (o, h) in h1.iter_mut().enumerate() {
            let mut acc = p[l1.b + o];
            for i in 0..l1.in_dim {
                acc += p[l1.w + o * l1.in_dim + i] * z[i];
            }
            *h = leaky(acc);
        }
        let mut h2 = [0.0; HIDDEN_2];
        for (o, h) in h2.iter_mut().enumerate() {
            let mut acc = p[l2.b + o];
            for i in 0..HIDDEN_1 {
                acc += p[l2.w + o * HIDDEN_1 + i] * h1[i];
            }
            *h = leaky(acc);
        }
        let mut y = p[l3.b];
        for i in 0..HIDDEN_2 {
            y += p[l3.w + i] * h2[i];
        }
        y
    }

    fn forward_train(&self, z: &[f64], rng: &mut SplitMix64) -> (f64, Trace) {
        let [l1, l2, l3] = layers(self.n);
        let p = &self.params;
        let keep_scale = 1.0 / (1.0 - DROPOUT);
        let mut t = Trace {
            pre1: [0.0; HIDDEN_1],
            out1: [0.0; HIDDEN_1],
            mask1: [0.0; HIDDEN_1],
            pre2: [0.0; HIDDEN_2],
            out2: [0.0; HIDDEN_2],
            mask2: [0.0; HIDDEN_2],
        };
        for o in 0..HIDDEN_1 {
            let mut acc = p[l1.b + o];
            for i in 0..l1.in_dim {
                acc += p[l1.w + o * l1.in_dim + i] * z[i];
            }
            t.pre1[o] = acc;
            t.mask1[o] = if rng.next_f64() < DROPOUT { 0.0 } else { keep_scale };
            t.out1[o] = leaky(acc) * t.mask1[o];
        }
        for o in 0..HIDDEN_2 {
            let mut acc = p[l2.b + o];
            for i in 0..HIDDEN_1 {
                acc += p[l2.w + o * HIDDEN_1 + i] * t.out1[i];
            }
            t.pre2[o] = acc;
            t.mask2[o] = if rng.next_f64() < DROPOUT { 0.0 } else { keep_scale };
            t.out2[o] = leaky(acc) * t.mask2[o];
        }
        let mut y = p[l3.b];
        for i in 0..HIDDEN_2 {
            y += p[l3.w + i] * t.out2[i];
        }
        (y, t)
    }

    /// Forward with no dropout that keeps the trace (masks are 1), for the step penalty of
    /// spec 7 section 7.1. It draws nothing from the stream, so the dropout draws of the
    /// normal training are the same with or without the penalty.
    fn forward_trace(&self, z: &[f64]) -> (f64, Trace) {
        let [l1, l2, l3] = layers(self.n);
        let p = &self.params;
        let mut t = Trace {
            pre1: [0.0; HIDDEN_1],
            out1: [0.0; HIDDEN_1],
            mask1: [1.0; HIDDEN_1],
            pre2: [0.0; HIDDEN_2],
            out2: [0.0; HIDDEN_2],
            mask2: [1.0; HIDDEN_2],
        };
        for o in 0..HIDDEN_1 {
            let mut acc = p[l1.b + o];
            for i in 0..l1.in_dim {
                acc += p[l1.w + o * l1.in_dim + i] * z[i];
            }
            t.pre1[o] = acc;
            t.out1[o] = leaky(acc);
        }
        for o in 0..HIDDEN_2 {
            let mut acc = p[l2.b + o];
            for i in 0..HIDDEN_1 {
                acc += p[l2.w + o * HIDDEN_1 + i] * t.out1[i];
            }
            t.pre2[o] = acc;
            t.out2[o] = leaky(acc);
        }
        let mut y = p[l3.b];
        for i in 0..HIDDEN_2 {
            y += p[l3.w + i] * t.out2[i];
        }
        (y, t)
    }

    /// Adds `dy * d(output)/d(params)` to `grad`.
    fn backward(&self, z: &[f64], t: &Trace, dy: f64, grad: &mut [f64]) {
        let [l1, l2, l3] = layers(self.n);
        let p = &self.params;
        let mut d2 = [0.0; HIDDEN_2];
        for i in 0..HIDDEN_2 {
            grad[l3.w + i] += dy * t.out2[i];
            d2[i] = dy * p[l3.w + i] * t.mask2[i] * leaky_slope(t.pre2[i]);
        }
        grad[l3.b] += dy;
        let mut d1 = [0.0; HIDDEN_1];
        for o in 0..HIDDEN_2 {
            for i in 0..HIDDEN_1 {
                grad[l2.w + o * HIDDEN_1 + i] += d2[o] * t.out1[i];
                d1[i] += p[l2.w + o * HIDDEN_1 + i] * d2[o];
            }
            grad[l2.b + o] += d2[o];
        }
        for o in 0..HIDDEN_1 {
            let d = d1[o] * t.mask1[o] * leaky_slope(t.pre1[o]);
            for i in 0..l1.in_dim {
                grad[l1.w + o * l1.in_dim + i] += d * z[i];
            }
            grad[l1.b + o] += d;
        }
    }

    pub fn all_finite(&self) -> bool {
        self.params.iter().all(|v| v.is_finite())
    }
}

/// Hybrid loss of one sample: `0.3 |e| + 0.7 e^2`.
#[inline]
pub fn hybrid_loss(prediction: f64, label: f64) -> f64 {
    let e = prediction - label;
    hp::MAE_WEIGHT * e.abs() + hp::MSE_WEIGHT * e * e
}

#[inline]
fn hybrid_grad(prediction: f64, label: f64) -> f64 {
    let e = prediction - label;
    let sign = if e > 0.0 {
        1.0
    } else if e < 0.0 {
        -1.0
    } else {
        0.0
    };
    hp::MAE_WEIGHT * sign + 2.0 * hp::MSE_WEIGHT * e
}

/// AdamW state (decoupled weight decay, PyTorch order: decay, then the Adam step).
pub struct AdamW {
    m: Vec<f64>,
    v: Vec<f64>,
    decay: Vec<bool>,
    beta1_t: f64,
    beta2_t: f64,
}

impl AdamW {
    pub fn new(n: usize) -> AdamW {
        let count = param_count(n);
        AdamW { m: vec![0.0; count], v: vec![0.0; count], decay: Net::decay_mask(n), beta1_t: 1.0, beta2_t: 1.0 }
    }

    fn step(&mut self, params: &mut [f64], grad: &[f64], lr: f64) {
        // beta^t by repeated products: no powf (spec 2, approved maths).
        self.beta1_t *= hp::BETA1;
        self.beta2_t *= hp::BETA2;
        let c1 = 1.0 - self.beta1_t;
        let c2 = 1.0 - self.beta2_t;
        for k in 0..params.len() {
            let g = grad[k];
            self.m[k] = hp::BETA1 * self.m[k] + (1.0 - hp::BETA1) * g;
            self.v[k] = hp::BETA2 * self.v[k] + (1.0 - hp::BETA2) * g * g;
            if self.decay[k] {
                params[k] -= lr * hp::WEIGHT_DECAY * params[k];
            }
            let m_hat = self.m[k] / c1;
            let v_hat = self.v[k] / c2;
            params[k] -= lr * (m_hat / (sqrt(v_hat) + hp::EPSILON));
        }
    }
}

/// One batch: forward with dropout, weighted hybrid loss, backward, clipping, AdamW step.
/// Returns `(sum of weighted losses, sum of weights)` measured before the update.
pub fn train_batch(
    net: &mut Net,
    opt: &mut AdamW,
    inputs: &[&[f64]],
    labels: &[f64],
    weights: &[f64],
    lr: f64,
    rng: &mut SplitMix64,
) -> (f64, f64) {
    let (loss, weight, _) = train_batch_penalised(net, opt, inputs, labels, weights, &[], 0.0, 0.0, lr, rng);
    (loss, weight)
}

/// One probe of the step penalty (spec 7 section 7.1): `raised` is the normalised input of
/// batch row `base` with more steps (raised in raw units, then normalised by the run).
pub struct Probe<'a> {
    pub base: usize,
    pub raised: &'a [f64],
}

/// [train_batch] plus the step penalty of spec 7 section 7.1: for every probe,
/// `lambda x w x max(0, f(raised) - f(base) + margin)` is added to the loss, divided by the
/// sum of the batch weights like the hybrid loss. `f` is the forward with no dropout, so the
/// penalty judges the model that will be written. When the hinge is active, its gradient
/// `lambda w (df(raised) - df(base)) / sum w` goes through the same manual backward.
///
/// With no probe, the result and every number are exactly those of [train_batch] before the
/// penalty existed (the penalty loop runs after the loss loop, and draws nothing).
/// Returns `(sum of weighted losses, sum of weights, sum of weighted penalties)`.
#[allow(clippy::too_many_arguments)]
pub fn train_batch_penalised(
    net: &mut Net,
    opt: &mut AdamW,
    inputs: &[&[f64]],
    labels: &[f64],
    weights: &[f64],
    probes: &[Probe],
    lambda: f64,
    margin: f64,
    lr: f64,
    rng: &mut SplitMix64,
) -> (f64, f64, f64) {
    let mut grad = vec![0.0; net.params.len()];
    let weight_sum: f64 = weights.iter().sum();
    let mut loss_sum = 0.0;
    for k in 0..inputs.len() {
        let (y, trace) = net.forward_train(inputs[k], rng);
        loss_sum += weights[k] * hybrid_loss(y, labels[k]);
        let dy = weights[k] * hybrid_grad(y, labels[k]) / weight_sum;
        net.backward(inputs[k], &trace, dy, &mut grad);
    }
    let mut penalty_sum = 0.0;
    let mut base_cache: Vec<Option<(f64, Trace)>> = Vec::new();
    if !probes.is_empty() {
        base_cache.resize_with(inputs.len(), || None);
    }
    for probe in probes {
        let k = probe.base;
        if base_cache[k].is_none() {
            base_cache[k] = Some(net.forward_trace(inputs[k]));
        }
        let Some((y_base, t_base)) = &base_cache[k] else { continue };
        let (y_raised, t_raised) = net.forward_trace(probe.raised);
        let rise = y_raised - y_base + margin;
        if rise > 0.0 {
            penalty_sum += lambda * weights[k] * rise;
            let d = lambda * weights[k] / weight_sum;
            net.backward(probe.raised, &t_raised, d, &mut grad);
            net.backward(inputs[k], t_base, -d, &mut grad);
        }
    }
    // Global norm clipping at 1.0.
    let norm = sqrt(grad.iter().map(|g| g * g).sum::<f64>());
    if norm > hp::GRAD_CLIP_NORM {
        let scale = hp::GRAD_CLIP_NORM / norm;
        for g in &mut grad {
            *g *= scale;
        }
    }
    opt.step(&mut net.params, &grad, lr);
    (loss_sum, weight_sum, penalty_sum)
}

/// `cos(pi * t)` for `t` in [0, 1], with `+ - * /` only.
///
/// Spec 2 approves `sqrt` and `exp` and forbids other transcendental functions, but its own
/// learning-rate schedule is a cosine. This is the way out chosen (SPEC_NOTES.md, point 20):
/// a fixed Taylor series in plain arithmetic, so the result is the same on every target.
pub fn cos_pi(t: f64) -> f64 {
    let t = t.clamp(0.0, 1.0);
    // cos(pi t) = -cos(pi (1 - t)): reduce to x in [0, pi/2].
    let (x, sign) = if t > 0.5 { (core::f64::consts::PI * (1.0 - t), -1.0) } else { (core::f64::consts::PI * t, 1.0) };
    let x2 = x * x;
    let mut term = 1.0;
    let mut sum = 1.0;
    for k in 1..=12u32 {
        let a = f64::from(2 * k - 1);
        let b = f64::from(2 * k);
        term = -term * x2 / (a * b);
        sum += term;
    }
    sign * sum
}

/// Learning rate of epoch `epoch` (0-based): cosine from 0.001 to 0.0001 over the maximum
/// number of epochs, no restart.
pub fn learning_rate(epoch: u32) -> f64 {
    let last = f64::from(hp::MAX_EPOCHS - 1);
    let t = f64::from(epoch.min(hp::MAX_EPOCHS - 1)) / last;
    hp::LR_END + 0.5 * (hp::LR_START - hp::LR_END) * (1.0 + cos_pi(t))
}

/// Fisher-Yates shuffle driven by the stream: index `floor(u * (i + 1))`.
pub fn shuffle(order: &mut [usize], rng: &mut SplitMix64) {
    for i in (1..order.len()).rev() {
        let j = ((rng.next_f64() * (i as f64 + 1.0)) as usize).min(i);
        order.swap(i, j);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn param_count_is_16n_plus_161() {
        assert_eq!(param_count(20), 481);
        assert_eq!(param_count(28), 609);
        let mut rng = SplitMix64::new(1);
        assert_eq!(Net::init(20, &mut rng, 0.0).params.len(), 481);
    }

    #[test]
    fn cosine_matches_known_values() {
        assert_eq!(cos_pi(0.0), 1.0);
        assert!((cos_pi(1.0) + 1.0).abs() < 1e-15);
        assert!(cos_pi(0.5).abs() < 1e-15);
        assert!((cos_pi(1.0 / 3.0) - 0.5).abs() < 1e-14);
        assert!((cos_pi(0.25) - core::f64::consts::FRAC_1_SQRT_2).abs() < 1e-14);
        assert!((learning_rate(0) - 0.001).abs() < 1e-18);
        assert!((learning_rate(299) - 0.0001).abs() < 1e-15);
        let mut previous = f64::INFINITY;
        for e in 0..300 {
            let lr = learning_rate(e);
            assert!(lr <= previous);
            previous = lr;
        }
    }

    #[test]
    fn backward_matches_finite_differences() {
        // Without dropout (masks forced to 1 through DROPOUT draws is not possible), compare the
        // gradient of the plain forward: build a trace with masks = 1 by hand.
        let n = 5;
        let mut rng = SplitMix64::new(7);
        let net = Net::init(n, &mut rng, 0.1);
        let z = [0.3, -1.2, 0.7, 2.0, -0.4];
        let [l1, l2, _] = layers(n);
        let mut t = Trace {
            pre1: [0.0; HIDDEN_1],
            out1: [0.0; HIDDEN_1],
            mask1: [1.0; HIDDEN_1],
            pre2: [0.0; HIDDEN_2],
            out2: [0.0; HIDDEN_2],
            mask2: [1.0; HIDDEN_2],
        };
        for o in 0..HIDDEN_1 {
            let mut acc = net.params[l1.b + o];
            for i in 0..n {
                acc += net.params[l1.w + o * n + i] * z[i];
            }
            t.pre1[o] = acc;
            t.out1[o] = leaky(acc);
        }
        for o in 0..HIDDEN_2 {
            let mut acc = net.params[l2.b + o];
            for i in 0..HIDDEN_1 {
                acc += net.params[l2.w + o * HIDDEN_1 + i] * t.out1[i];
            }
            t.pre2[o] = acc;
            t.out2[o] = leaky(acc);
        }
        let mut grad = vec![0.0; net.params.len()];
        net.backward(&z, &t, 1.0, &mut grad);
        let h = 1e-6;
        for k in 0..net.params.len() {
            let mut plus = net.clone();
            plus.params[k] += h;
            let mut minus = net.clone();
            minus.params[k] -= h;
            let numeric = (plus.forward(&z) - minus.forward(&z)) / (2.0 * h);
            assert!((numeric - grad[k]).abs() < 1e-6, "param {k}: {numeric} vs {}", grad[k]);
        }
    }

    #[test]
    fn penalty_gradient_matches_finite_differences() {
        // The gradient of f(raised) - f(base) built from two no-dropout traces must be the
        // numeric derivative of the plain forward difference.
        let n = 5;
        let mut rng = SplitMix64::new(9);
        let net = Net::init(n, &mut rng, 0.2);
        let base = [0.3, -1.2, 0.7, 2.0, -0.4];
        let raised = [0.3, -1.2, 1.9, 2.8, -0.4];
        let (_, tb) = net.forward_trace(&base);
        let (_, tr) = net.forward_trace(&raised);
        let mut grad = vec![0.0; net.params.len()];
        net.backward(&raised, &tr, 1.0, &mut grad);
        net.backward(&base, &tb, -1.0, &mut grad);
        let h = 1e-6;
        for k in 0..net.params.len() {
            let mut plus = net.clone();
            plus.params[k] += h;
            let mut minus = net.clone();
            minus.params[k] -= h;
            let diff = |m: &Net| m.forward(&raised) - m.forward(&base);
            let numeric = (diff(&plus) - diff(&minus)) / (2.0 * h);
            assert!((numeric - grad[k]).abs() < 1e-6, "param {k}: {numeric} vs {}", grad[k]);
        }
        // forward_trace gives the plain forward value and draws nothing.
        assert_eq!(net.forward_trace(&base).0, net.forward(&base));
    }

    #[test]
    fn no_probe_gives_exactly_the_plain_batch() {
        let n = 4;
        let mut rng = SplitMix64::new(5);
        let start = Net::init(n, &mut rng, 0.1);
        let xs: Vec<Vec<f64>> = (0..8).map(|k| (0..n).map(|i| ((k * 7 + i * 3) % 11) as f64 / 5.0 - 1.0).collect()).collect();
        let inputs: Vec<&[f64]> = xs.iter().map(|x| x.as_slice()).collect();
        let labels: Vec<f64> = (0..8).map(|k| k as f64 / 10.0).collect();
        let weights = vec![1.0; 8];
        let (mut a, mut b) = (start.clone(), start);
        let (mut oa, mut ob) = (AdamW::new(n), AdamW::new(n));
        let (mut ra, mut rb) = (SplitMix64::new(77), SplitMix64::new(77));
        let la = train_batch(&mut a, &mut oa, &inputs, &labels, &weights, 0.001, &mut ra);
        let lb = train_batch_penalised(&mut b, &mut ob, &inputs, &labels, &weights, &[], 20.0, 0.0075, 0.001, &mut rb);
        assert_eq!(a, b);
        assert_eq!(la, (lb.0, lb.1));
        assert_eq!(lb.2, 0.0);
        assert_eq!(ra.next_u64(), rb.next_u64());
    }

    #[test]
    fn shuffle_is_a_permutation_and_deterministic() {
        let mut a: Vec<usize> = (0..100).collect();
        let mut b = a.clone();
        shuffle(&mut a, &mut SplitMix64::new(3));
        shuffle(&mut b, &mut SplitMix64::new(3));
        assert_eq!(a, b);
        let mut sorted = a.clone();
        sorted.sort_unstable();
        assert_eq!(sorted, (0..100).collect::<Vec<_>>());
        assert_ne!(a, (0..100).collect::<Vec<_>>());
    }
}
