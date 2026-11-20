# SPEC 6 — Plugin ML AIMI : contrat hôte et amendements

**Auteur : MTRDIAB**
**Date : 19 novembre 2026**
**Branche : `kmp-aimi-PluginLM`**
**Statut : PROJET — à valider par l'auteur.** Une fois validée, cette SPEC prévaut sur les
SPEC 0 à 5 pour tous les points qu'elle cite. Partout ailleurs, les SPEC 0 à 5 restent en vigueur.

---

## 1. Décisions de l'auteur (19 novembre 2026)

1. **Le plugin est un plugin AAPS séparé d'AIMI.** Il peut servir à plusieurs algorithmes
   (« hôtes »). Hôtes V1 : **AIMI et OpenAPS SMB**. AutoISF n'est pas un hôte V1.
2. **Le plugin publie un contrat, l'hôte se branche.** Le plugin définit précisément ce qu'il
   attend d'un hôte (§3) et ce qu'il rend (§2). C'est à chaque algorithme de se brancher en
   respectant ces attendus. Le plugin ne contient aucun code propre à un hôte.
3. **Le module est `plugins/aimi-learning`** (la coquille actuelle est réutilisée). Il est
   détaché de `:plugins:aimi-contracts` : le plugin ne dépend d'aucun type propre à AIMI.
4. **Le label d'entraînement est l'erreur de prédiction de l'hôte**, mesurée sur la courbe
   qui donne `eventualBG` (§4). Il remplace les labels résiduels « décidé − baseline » et
   « pré-caps − baseline » (H-J, H-N).

La marque reste « Plugin ML AIMI — MTRDIAB » et les clés restent `aimi_ml_*` (décision n° 2 de la
SPEC 0) : c'est un nom, pas une dépendance.

---

## 2. Ce que le plugin fournit

### 2.1 Principe

- L'interface vit dans **`core:interfaces`**. Les hôtes (dans `plugins/aps`) appellent
  l'interface ; le plugin l'implémente. `plugins/aps` ne dépend **jamais** de `aimi-learning`.
- **Un seul appel par tick et par hôte.** Le même appel sert à la capture : le plugin enregistre
  la requête même quand l'inférence est coupée. L'hôte ne contient aucun code de capture.
- Plugin absent ou désactivé, hôte non accepté, noyau Rust non chargé, pas de modèle :
  l'appel rend `null`, et la dose est la baseline de l'hôte, comme sans plugin.

### 2.2 Types (à créer dans `core:interfaces`, package `app.aaps.core.interfaces.aps.ml`)

```kotlin
/** Courbe de prédiction d'où vient eventualBG (§4.2). */
enum class MlPredCurve { IOB, COB, UAM, ZT, HOST_DEFINED }

/**
 * Tout ce que l'hôte connaît déjà au tick. Que des scalaires neutres :
 * aucun type propre à un algorithme (pas d'OapsProfileAimi, pas de GlucoseStatusAIMI).
 * Le sens exact de chaque champ est donné au §3.2.
 */
data class MlSmbRequest(
    val hostId: String,
    val hostBaselineVersion: Int,
    val timestamp: Long,
    val bgMgdl: Double,
    val deltaMgdl5m: Double?,
    val shortAvgDeltaMgdl5m: Double?,
    val longAvgDeltaMgdl5m: Double?,
    val iobU: Double?,
    val cobG: Double?,
    val targetBgMgdl: Double?,
    val sensUsedMgdlPerU: Double?,
    val sensitivityRatio: Double?,
    val profileIsfMgdlPerU: Double?,
    val profileIcGPerU: Double?,
    val profileBasalUPerH: Double?,
    val insulinEndHours: Double?,
    val baselineSmbU: Double,
    val eventualBgMgdl: Double?,
    val predBg30Mgdl: Double?,
    val predCurve: MlPredCurve?,
    val maxIobU: Double?,
    val smbIntervalMin: Int?,
)

/** Le résultat. Déjà borné par le plugin (cap SPEC 4 + couverture). */
data class MlSmbAdjustment(
    val adjustmentU: Double,         // a(t), signé, |a(t)| ≤ capU
    val capU: Double,                // cap utilisé à ce tick, pour que l'hôte vérifie
    val modelId: String,
)

interface MlSmbAdjuster {
    /** Synchrone, sans I/O, ne lève jamais. null = garder la baseline. */
    fun adjust(request: MlSmbRequest): MlSmbAdjustment?

    /** Fin de tick : la dose SMB finale après les caps de l'hôte (audit décidé / délivré). */
    fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?)
}
```

Les features F10–F13 (TDD) et F16 (âge du dernier repas) ne sont **pas** dans la requête :
le plugin les calcule lui-même depuis les traitements (SPEC 1 §3.5), pour tous les hôtes de la
même façon.

### 2.3 Fourniture (Metro)

- `aimi-learning` fournit l'implémentation par `@ContributesBinding(AppScope::class)`.
- Le plugin est toujours compilé dans l'application ; il est activé ou non par ses réglages.
  Désactivé, `adjust` rend `null` sans rien enregistrer.
- **Hôtes acceptés en V1** : `hostId ∈ {"AIMI", "OPENAPS_SMB"}`. Un autre `hostId` reçoit
  `null` et n'est pas capturé (compteur `rejectedUnknownHost`). Accepter un nouvel hôte demande
  une révision de cette SPEC, pas une modification du code de l'hôte du plugin.
- **Nouvelles dépendances de modules** (accord de l'auteur nécessaire, CLAUDE.md) :
  `aimi-learning` → `core:interfaces`, `core:keys`, et l'accès à la base (`database`).
  `plugins/aps` ne gagne **aucune** dépendance : il voit seulement l'interface du core.

---

## 3. Ce que le plugin attend d'un hôte

Un hôte est conforme s'il respecte **toutes** les règles de cette section. Le plugin ne
vérifie que ce qu'il peut vérifier (§3.4) ; le reste est la responsabilité de l'hôte, prouvée
par ses tests.

### 3.1 Identité

- **A1.** `hostId` : chaîne ASCII stable, 16 caractères au plus, jamais réutilisée pour un
  autre algorithme. Elle est écrite dans la table, le registre et l'artefact.
- **A2.** `hostBaselineVersion` : entier que l'hôte augmente à chaque changement de la
  définition de sa baseline (§3.3). Un changement de version est un événement de régime (H-F).

### 3.2 Champs de la requête

| Champ | Ce que l'hôte doit y mettre | Absent |
|---|---|---|
| `timestamp` | Horodatage du tick (epoch ms), le même que celui de l'`APSResult` du tick | interdit |
| `bgMgdl` | Glycémie utilisée par le tick | interdit |
| `deltaMgdl5m`, `shortAvgDeltaMgdl5m`, `longAvgDeltaMgdl5m` | Deltas utilisés par le tick, en mg/dL par 5 min | `null` |
| `iobU`, `cobG` | IOB totale et COB utilisées par le tick | `null` (jamais 0 pour « inconnu ») |
| `targetBgMgdl` | Cible effective du tick, cible temporaire comprise | `null` |
| `sensUsedMgdlPerU` | ISF **réellement utilisée** pour calculer la dose de ce tick (ISF dynamique si active, sinon ISF du profil) | `null` |
| `sensitivityRatio` | Ratio autosens du tick (1,0 = neutre) | `null` |
| `profileIsfMgdlPerU`, `profileIcGPerU`, `profileBasalUPerH` | Valeurs du profil effectif à l'heure du tick | `null` |
| `insulinEndHours` | Fin d'action de l'insuline du profil effectif, en heures (pas `OapsProfile.dia`, voir §6.3) | `null` |
| `baselineSmbU` | §3.3 | interdit |
| `eventualBgMgdl` | `eventualBG` du tick | `null` |
| `predBg30Mgdl`, `predCurve` | §4.2 | `null` |
| `maxIobU` | Max IOB effectif du tick | `null` |
| `smbIntervalMin` | Intervalle SMB effectif du tick | `null` |

Toute valeur non finie (NaN, ±∞) doit être envoyée comme `null`.

### 3.3 La baseline

- **A3.** `baselineSmbU` est la dose SMB que l'hôte veut donner **avant ses caps**, en U.
- **A4.** C'est une valeur **déterministe** : sans aucun ajustement ML, sans boost appliqué après
  un cap.
- **A5.** Quand l'hôte ne veut pas ou ne peut pas donner de SMB à ce tick, il appelle quand même
  `adjust` avec `baselineSmbU = 0.0`. Le cap vaut alors 0 et `a(t) = 0` ; la capture reste complète.

### 3.4 Moment et usage du résultat

- **A6.** Un seul appel `adjust` par tick, **avant** les caps de l'hôte. Aucun deuxième appel.
- **A7.** L'hôte vérifie `|adjustmentU| ≤ capU` et `capU ≤ 0,15 U` (plafond SPEC 4, ou 0,50 U en
  extension montée agressive). Sinon il ignore le résultat et journalise. Le plugin vérifie
  lui aussi, avant de répondre.
- **A8.** L'hôte calcule `refined = baselineSmbU + adjustmentU`, puis applique **tous** ses caps
  et gardes, sans changement. Le résultat ne contourne aucun cap.
- **A9.** Aucun mélange pondéré, aucun boost après les caps au nom du ML.
- **A10.** En fin de tick, l'hôte appelle `reportFinal` avec la dose SMB finale (`0.0` si aucune
  SMB, `null` si inconnue).
- **A11.** L'hôte est entièrement fonctionnel si `adjust` rend `null` à chaque tick.
- **A12.** L'appel ne doit rien coûter de notable : il ne bloque pas, ne fait pas d'I/O, ne lève
  pas d'exception. Le plugin le garantit de son côté (SPEC 5 §5, règles 1 et 2).

### 3.5 Branchements de référence V1

| Hôte | `hostId` | Fichier | `baselineSmbU` | Caps de l'hôte appliqués après |
|---|---|---|---|---|
| OpenAPS SMB | `OPENAPS_SMB` | `openAPSSMB/DetermineBasalSMB.kt`, calcul de `microBolus` | `insulinReq / 2`, avant `min(…, maxBolus)` et avant l'arrondi à `bolus_increment` | `maxBolus` (`maxSMBBasalMinutes` / `maxUAMSMBBasalMinutes`), arrondi au pas, suite inchangée |
| AIMI | `AIMI` | `openAPSAIMI/DetermineBasalAIMI2.kt` + `SmbInstructionExecutor` (SPEC 5 §1.2.4) | baseline de l'exécuteur après L6 | `FinalizeAndCapSmb` et les gardes AIMI |

- `hostBaselineVersion` : 1 pour SMB, 2 pour AIMI (`EXECUTOR_V1`, SPEC 1 col. 36).
- Pour SMB, la baseline est déjà une seule ligne, sans boost après les caps : aucun
  nettoyage. Le lot L6 ne concerne qu'AIMI.
- Modification minimale du code oref de SMB : un appel `adjust` avant `min(…, maxBolus)` et un
  appel `reportFinal` en fin de tick. Rien d'autre ne change dans ce fichier.
- Ces branchements sont du **code de l'hôte** (dans `plugins/aps`), pas du code du plugin.

---

## 4. Label : erreur de prédiction sur la courbe d'eventualBG

### 4.1 Pourquoi

Un label qui est la décision de l'algorithme ne permet que de l'imiter. Avec le label natif
`PRE_CAP` (H-N), le résidu valait même zéro sur toutes les lignes natives
(`(B + a) − a − B = 0`). Le label doit contenir **ce qui s'est passé ensuite**.

### 4.2 Prédiction à +30 min (attendu de l'hôte)

`eventualBG` est une valeur de fin de courbe (plusieurs heures). Pour la comparer à la
glycémie observée à +30 min, l'hôte fournit **la courbe d'où vient `eventualBG`, au point
+30 min** (indice 6 d'une série à 5 min) :

- **OpenAPS SMB** (`DetermineBasalSMB`, calcul de `eventualBG`) :
  `eventualBG = max(naive_eventualBG + deviation, fin de COBpredBGs, fin de UAMpredBGs)`.
  - le terme COB gagne ⇒ `predCurve = COB`, `predBg30 = COBpredBGs[6]` ;
  - le terme UAM gagne ⇒ `predCurve = UAM`, `predBg30 = UAMpredBGs[6]` ;
  - sinon ⇒ `predCurve = IOB`, `predBg30 = IOBpredBGs[6]`.
  - En cas d'égalité, l'ordre est IOB, puis COB, puis UAM.
- **AIMI** : `eventualBG` est un état de travail (`work.eventualBG`) qui n'est pas lié à une
  seule courbe. **À vérifier avant le branchement AIMI** (§8, H6-1) ; d'ici là,
  `predCurve = HOST_DEFINED` et l'hôte AIMI doit écrire quelle courbe il fournit.
- Courbe plus courte que 7 points, ou valeur non finie ⇒ `predBg30Mgdl = null`, ligne hors corpus.

### 4.3 Formule (remplace la formule et l'homogénéité de la SPEC 2 étape 5)

```
y = (outcomeBg30Mgdl − predBg30Mgdl) / sensUsedMgdlPerU        [U]
```

- Signe : glycémie observée **au-dessus** de la prédiction ⇒ `y > 0` ⇒ l'hôte a sous-estimé
  le besoin dans ce contexte.
- Le modèle apprend le **biais systématique de la prédiction de l'hôte**, par contexte, traduit
  en insuline. Il n'apprend plus la décision de l'hôte.
- Le label **ne dépend plus de la baseline**. La baseline ne sert plus qu'au cap et au véto.
- `|y| > 1,0 U` ⇒ ligne exclue (jamais bornée), compteur `label_outlier_excluded`.
- En phase ACTIVE, `a(t)` change l'insuline donnée, donc la glycémie observée. Règle : lignes
  `decisionOrigin = ML` avec `|a(t)| > 0,005 U` ⇒ exclues de l'entraînement, compteur
  `label_ml_influenced_excluded`.

### 4.4 Nouveau filtre F11 (SPEC 1 §4)

**F11 — Fenêtre de label perturbée.** Exclusion si, dans `(tick ; tick + 30 min]`, il existe
une entrée `carbs` de `amount > 0`, ou un bolus `NORMAL` (manuel ou calculateur), ou un
`TemporaryTarget` qui démarre. Bit `0x400` (le bit `0x800` reste « mode dégradé »).
Compteur `excludedF11LabelWindowDisturbed`. Les SMB de l'hôte dans la fenêtre ne frappent pas :
ils font partie du fonctionnement normal que la prédiction devait couvrir.

### 4.5 Conséquence pour le bootstrap (H-M)

`resultJson.predBGs` et `resultJson.eventualBG` existent dans l'historique des deux hôtes. Le
label bootstrap a donc **le même sens** que le label natif : il ne dépend plus de la formule
proxy. **Proposition de l'agent, à trancher par l'auteur :** garder H-M en V1 (candidat
bootstrap non promouvable) par prudence, et réévaluer après la première comparaison
bootstrap / natif.

---

## 5. Amendements aux SPEC 1 à 5

### 5.1 SPEC 1 (table)

- Colonne `algorithm` : contient le `hostId` (`AIMI`, `OPENAPS_SMB`). NULL seulement en mode
  dégradé. Étape R4 : les deux hôtes V1 sont importés, chacun avec son lecteur de JSON
  (`GlucoseStatusAIMI` + `OapsProfileAimi` ; `GlucoseStatusSMB` + `OapsProfile`). Les runs
  d'autres algorithmes (AMA, AutoISF) sont comptés et ignorés.
- Nouvelles colonnes (même migration 36 → 37) : `predBg30Mgdl REAL`, `predCurve TEXT`
  (NULL autorisé), et `sensUsedMgdlPerU REAL` qui remplace `variableSensMgdlPerU`
  (`DetermineBasalSMB` met `variable_sens` à null hors DynISF). Total : 54 colonnes.
- `labelSmbU` et `labelKind` restent, pour l'audit seulement (dose décidée par l'hôte). Le label
  d'entraînement n'est plus stocké : la SPEC 2 le calcule depuis `outcomeBg30Mgdl`,
  `predBg30Mgdl` et `sensUsedMgdlPerU`.
- Règle du corpus §4.11 : ajouter `predBg30Mgdl IS NOT NULL` et `sensUsedMgdlPerU > 0`.
  `baselineSmbU IS NOT NULL` reste exigé (pour le cap).
- F20 : source = fin d'action de l'insuline du profil effectif (§6.3), pour tous les hôtes.

### 5.2 SPEC 2 (entraînement)

- **Un run porte sur un seul hôte.** Il reste homogène en `baselineFormulaVersion`. Il n'est
  plus homogène en `labelKind` (le label n'en dépend plus).
- Étape 5 : formule du §4.3 ; compteurs `label_missing_prediction_excluded`,
  `label_outlier_excluded`, `label_ml_influenced_excluded` ;
  `label_definition = "pred_error_eventual_curve_30min_U_v1"` dans le journal.
- Étape 2 (régime) : un changement d'hôte, ou de `hostBaselineVersion`, est un événement de régime.

### 5.3 SPEC 3 (format)

- `TRAINING_META` : ajouter `host_id` (16 octets ASCII, complétés par 0x00) dans les octets
  réservés, en queue de payload (pas de changement de `format_version`).
- Un lecteur refuse un artefact dont `host_id` diffère de l'hôte appelant : nouveau code
  `E_HOST_MISMATCH` (0x1C).

### 5.4 SPEC 4 (portes, registre)

- **Registre** : un anneau N = 3 **par hôte** ; champ `hostId` obligatoire ; « au plus un modèle
  ACTIVE » devient « au plus un modèle ACTIVE par hôte ».
- **Étape 1** : la métrique primaire devient la **MAE de l'erreur de prédiction** :
  `MAE_cand = moyenne |y(t) − r(t)|` contre `MAE_const = moyenne |y(t) − médiane_train(y)|`,
  seuil `ratio ≤ 0,95` inchangé. La MAE de composition `|C − D|` est supprimée : elle mesurait
  l'imitation de la décision. Garde-fou RMSE : même changement.
- **Étape 3 (véto hypo)** : `excès(t) = a(t)`. Véto si un tick suivi d'une lecture < 70 mg/dL
  dans l'heure a `excès(t) > 0,02 U`. Lignes natives seulement.
- **Étape 4 (rejeu différentiel)** : bras simulé « baseline de l'hôte + a(t) ».
- **Étape 6 (couverture)** : par hôte.

### 5.5 SPEC 5 (intégration)

- §1.1 (capture) : la capture native passe par `adjust` et `reportFinal`. `SmbSampleBuffer` et
  `SmbSampleWriter` restent dans `aimi-learning` ; aucun branchement de capture dans les hôtes.
- §1.2.1 (port) : `AimiSmbRefiner` dans `aimi-contracts` est **remplacé** par `MlSmbAdjuster`
  dans `core:interfaces`.
- §1.2.3 (installation) : l'implémentation est fournie par Metro ; le noyau Rust est chargé au
  démarrage du plugin ML, plus par `OpenAPSAIMIPlugin`.
- §2.2 (écran d'état) : l'écran appartient au plugin ML, pas à `AimiLearnedScreen`. Une section
  par hôte (modèle actif, anneau, shadow, couverture).
- §2.4 (réglages) : les clés `aimi_ml_*` vivent dans les réglages du plugin ML, pas dans le
  manifeste AIMI. Les interrupteurs d'inférence et d'ajustement existent **par hôte**
  (ex. `aimi_ml_adjustment_smb`). Nommage à valider (§9).
- §2.3 (consentement) : l'ajustement s'active **hôte par hôte**, avec un texte qui dit
  clairement que la dose SMB de cet algorithme peut être ajustée.

---

## 6. Points relevés dans le code pendant cette révision

1. `DetermineBasalSMB` ne remplit `rT.variable_sens` qu'en mode DynISF. D'où le champ
   `sensUsedMgdlPerU` : la sensibilité réellement utilisée au tick.
2. `GlucoseStatus` est une interface commune ; les profils ne le sont pas (`OapsProfile`,
   `OapsProfileAimi` sont des classes séparées). D'où la requête en scalaires neutres.
3. **`OapsProfile.dia` porte le commentaire « AMA only ».** La source de F20 prévue par la
   SPEC 1 (`profileJson.$.dia`) n'est donc pas fiable pour SMB. F20 doit venir de la fin
   d'action de l'insuline du profil effectif.

---

## 7. Impact sur les lots

| Lot | Changement |
|---|---|
| L0 | Schéma F01–F20 + **contrat `MlSmbAdjuster` dans `core:interfaces`** + `MlPredCurve` |
| L1 | Table avec les colonnes du §5.1 ; détacher `aimi-learning` de `aimi-contracts` ; plugin AAPS (réglages, écran minimal) ; capture via `adjust` |
| **L1b (nouveau, côté hôtes)** | Branchement de SMB et d'AIMI selon le §3, chacun dans son propre code, avec ses tests de conformité (A1–A12). Aucun ajustement appliqué tant que l'interrupteur d'ajustement est coupé |
| L6 | AIMI seulement |
| L7 | Bootstrap des deux hôtes, un lecteur JSON par hôte |
| L2, L3, L4, L5, L8, L9 | Inchangés sur le fond ; partout « par hôte » |

---

## 8. Hypothèses à vérifier

- **H6-1** — AIMI : quelle courbe de `rT.predBGs` correspond à `work.eventualBG` ? À trancher
  avant le branchement AIMI.
- **H6-2** — Historique : `resultJson.predBGs` est-il conservé dans `apsResults` pour SMB sur
  90 jours ? (taux de présence mesuré au premier import).
- **H6-3** — L'indice 6 vaut +30 min seulement si la série est à pas de 5 min ; à vérifier pour
  les deux hôtes avec un CGM à 1 min.

## 9. Décisions restantes pour l'auteur

1. Garder H-M (bootstrap non promouvable) en V1 ? Proposition : oui (§4.5).
2. Nommage des interrupteurs par hôte (§5.5).
3. Accord sur les nouvelles dépendances du module `aimi-learning` (§2.3).
