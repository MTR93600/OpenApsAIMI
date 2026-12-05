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
| `bgTimestamp` | Horodatage de la lecture CGM derrière `bgMgdl` (peut être plus ancien que le tick). Le résultat à +30 min est apparié sur cette heure, pas sur l'heure du tick (revue du 20 nov. 2026) | interdit (à défaut : `timestamp`) |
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
- **A7.** L'hôte est une **seconde barrière indépendante** (revue du 20 nov. 2026). Il n'accepte
  la réponse que si : toutes les valeurs sont finies ; `0 ≤ capU ≤ 0,15 U` ;
  `|adjustmentU| ≤ capU` ; et `|adjustmentU| ≤ 0,5 × baselineSmbU` (plafond relatif de 50 % de
  la SPEC 4, vérifié par l'hôte lui-même). Sinon il ignore le résultat et journalise. L'extension
  « montée agressive » à 0,50 U n'est **pas** acceptée par un hôte tant qu'il ne voit pas lui-même
  le contexte de montée : elle demandera une révision de cette règle. Le plugin vérifie lui aussi,
  avant de répondre.
- **A8.** L'hôte calcule `refined = baselineSmbU + adjustmentU`, puis applique **tous** ses caps
  et gardes, sans changement. Le résultat ne contourne aucun cap. En particulier, un cap que
  l'hôte applique **avant** la baseline (OpenAPS SMB : `insulinReq` ramené à `max_iob − iob`) doit
  être réappliqué au résultat : `refined ≤ max(0, max_iob − iob)` (revue du 20 nov. 2026).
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

### 4.5 Conséquence pour le bootstrap : H-M est retiré (Math, 20 nov. 2026)

`resultJson.predBGs` et `resultJson.eventualBG` existent dans l'historique des deux hôtes. Le
label bootstrap a donc **le même sens** que le label natif : il ne dépend plus de la formule
proxy. La raison d'être de H-M (deux cibles différentes) a disparu.

**Décision : H-M est retiré.** Le premier modèle est construit à partir d'une **copie des
données de la BDD AAPS existante** (bootstrap, SPEC 1 : copie dans `aimiMlSamples`, protégée de
la purge AAPS). Ce modèle entre en shadow et **peut être promu**, mais **uniquement sur preuve
native** : toutes les portes contraignantes de la SPEC 4 (held-out, véto hypo, rejeu) sont
évaluées sur les lignes natives capturées pendant le shadow B2 (règle H-L, inchangée).
Conséquences :
- le champ `promotionEligible` du registre et le marquage `promotion_eligible = false` du journal
  (SPEC 2 étape 5, SPEC 4 §2.2) sont supprimés ;
- deux risques restent, et ce sont les portes natives qui les couvrent : (1) l'historique a été
  produit par d'anciennes versions du code de l'hôte, dont la prédiction a pu changer ; (2) les
  features reconstruites diffèrent un peu des features du tick (deltas sur valeurs brutes, TDD
  recalculée). Un modèle qui a appris un biais périmé échoue aux portes natives ;
- première activation possible pour un utilisateur avec historique : environ 6 jours de shadow
  (H-O), au lieu d'environ 3 semaines avec H-M.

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
  (préfixe `AIMI_ML_<HÔTE>`, ex. `aimi_ml_smb_adjustment`, §9).
- §2.3 (consentement) : l'ajustement s'active **hôte par hôte**, avec un texte qui dit
  clairement que la dose SMB de cet algorithme peut être ajustée.

---

## 5 bis. Information de l'utilisateur, en particulier quand il démarre de zéro

### 5 bis.1 Les trois situations de départ

Le plugin détecte la situation au premier démarrage (SPEC 5 §2.3, écran 1) et l'affiche :

| Situation | Détection | Chemin |
|---|---|---|
| **Historique suffisant** | Bootstrap possible, profondeur ≥ 30 jours | Copie de la BDD → premier modèle → shadow (~6 jours) → activation proposée |
| **Historique court** | Bootstrap possible mais profondeur < 30 jours (`insufficientDepth`) | Copie de ce qui existe, puis collecte jusqu'aux seuils ; le modèle n'est entraîné que quand les seuils sont atteints |
| **Départ de zéro** | Aucun run de l'hôte dans la BDD (nouvel utilisateur AAPS, ou nouvel hôte) | Voie lente (SPEC 4 §3) : collecte 7 jours → shadow 14 jours → activation proposée |

### 5 bis.2 Ce que l'écran doit dire à un utilisateur qui démarre de zéro

L'écran d'état (§5.5) affiche, pour chaque hôte, une **carte de progression** :

1. **L'étape en cours**, en mots simples : « Collecte des données », « Évaluation silencieuse »
   (shadow), « Prêt à être activé », « Actif ».
2. **Des compteurs réels**, jamais des pourcentages inventés :
   - jours de collecte faits / jours nécessaires ;
   - échantillons utilisables / échantillons nécessaires (2 000) ;
   - échantillons où une dose a été donnée / nécessaires (50, dont 15 hors repas déclaré) ;
   - pendant le shadow : jours faits / 14, prédictions faites / 4 000.
3. **Une date estimée** de la prochaine étape, calculée sur le rythme réel des 3 derniers jours,
   marquée « estimation » et jamais présentée comme une promesse.
4. **Ce qui fait repartir un compteur**, dit avant que cela arrive : un changement de profil de
   10 % ou plus (ISF, ratio glucides, basale), un changement de pompe, de capteur ou
   d'algorithme. Le texte explique que c'est voulu : le plugin ne doit pas apprendre sur deux
   situations différentes mélangées.
5. **Ce que l'utilisateur peut faire pour aider** : garder la boucle fermée et le capteur en
   marche, saisir ses glucides, éviter les changements de profil inutiles pendant la collecte.
   Il ne peut pas accélérer l'apprentissage autrement, et l'écran le dit.
6. **La couverture par situation** (SPEC 1 §6.3) en langage simple : « repas déclarés : assez
   de données », « nuit : pas encore assez », etc. Le texte dit que dans une situation sans assez
   de données, le plugin ne change rien à la dose (facteur de couverture 0).

### 5 bis.3 Messages fixes (toutes situations)

L'écran et le parcours d'activation affichent, sans jargon :

- **Ce que fait le plugin** : il peut ajouter ou retirer une petite quantité d'insuline à la
  micro-dose (SMB) que l'algorithme a déjà décidée ; au départ, au plus 0,05 U par dose.
- **Ce qu'il ne fait jamais** : il ne donne pas d'insuline quand l'algorithme n'en donne pas ;
  il ne passe au-dessus d'aucune limite (max IOB, max SMB, arrêt en hypo) ; il ne change pas la
  basale.
- **Rien ne change sans l'accord de l'utilisateur** : la collecte et l'évaluation silencieuse
  ne modifient aucune dose ; l'activation demande un geste explicite, hôte par hôte.
- **Comment l'arrêter** : un interrupteur, effet au prochain cycle de boucle.
- **Mise en garde** : le plugin est un outil logiciel, pas un avis médical. Avant d'activer
  l'ajustement, parlez-en avec votre équipe soignante. Continuez à surveiller votre glycémie
  comme d'habitude.

Les jargons inévitables (SMB, IOB, shadow) sont expliqués une fois, en une phrase, à leur
première apparition.

### 5 bis.4 Notifications

- Fin de la collecte (passage en évaluation silencieuse) : notification simple.
- « Prêt à être activé » : notification qui ouvre l'écran ; **aucune activation automatique**.
- Compteur remis à zéro par un événement de régime : notification qui en donne la cause.
- Rétrogradation, retour arrière ou quarantaine (SPEC 4 §4.3) : toujours notifiés (inchangé).

### 5 bis.5 Règles d'écriture des textes

- Chaînes en anglais simple dans `values/strings.xml` uniquement (traductions par Crowdin) ;
  `comment="…"` seulement pour les chaînes à paramètres (compteurs, dates).
- Valeurs et unités par gabarits de format, jamais par concaténation (CLAUDE.md).
- Le texte de ce §5 bis est le **contenu attendu**, pas le texte final : le texte final est
  relu par l'auteur avant le lot qui crée l'écran.

### 5 bis.6 Partie « Entraînement sur ce téléphone » (lot F)

**État : écrit dans le code, ordre et textes à confirmer par l'auteur.**

La carte du modèle AIMI montre, entre la liste des modèles et les runs de boucle, une partie
« Training on this phone ». Elle ne montre que l'état enregistré, jamais une valeur inventée.

- **Dernier entraînement.** Lu dans `AimiTrainLastStartMs` et `AimiTrainLastOutcome`.
  - Aucun départ et aucun résultat : « aucun entraînement ».
  - Un départ plus récent que le résultat enregistré : « aucun résultat enregistré » (il tourne
    encore, ou l'app a été fermée pendant le run). L'ancien résultat n'est pas montré. La même
    règle vaut pour un résultat d'un type inconnu dont l'heure se lit.
  - Sinon : l'heure et le résultat, en mots simples, un texte par `TrainingOutcomeKind`. Un type
    inconnu (version plus récente) est montré comme « autre » avec son code brut.
  - Le code brut n'est montré (petit texte) que pour KERNEL_FAILED, MODEL_NOT_ACCEPTED,
    REGISTRY_REFUSED et « autre ».
  - Nombre d'échantillons : « disponibles / 2 000 nécessaires » pour NOT_ENOUGH_DATA,
    « utilisés » sinon.
- **Prochain entraînement.** Le premier cas qui s'applique, dans cet ordre : plugin arrêté,
  moteur absent, puis l'attente qui finit le plus tard (garde de 14 jours du challenger, ou
  règle des 24 h), puis liste des modèles illisible (un run démarré maintenant s'arrêterait tout
  de suite, et consommerait les 24 h), puis « peut démarrer maintenant ». Les règles sont celles
  du worker (`TrainingRules.isDue`, `challengerKeepsItsPlace`, `challengerHoldEndsAtMs`). Le
  téléphone ne vérifie que pendant un tick AIMI.
- **Après l'entraînement.** Tant que `RegistryMachine.promoteToReady` n'a pas d'appelant en
  production, aucun modèle ne passe de SHADOW à READY. Le texte le dit : le nouveau modèle est
  seulement observé, il n'est jamais proposé dans cette version. Quand l'étape de comparaison
  existera, ce texte devra changer.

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

- **H6-1 — RÉPONDU (recherche du 20 nov. 2026).** Aucune courbe publiée dans `rT.predBGs` ne donne
  l'`eventualBG` d'AIMI. En fin de tick, `work.eventualBG` vient de l'un de trois endroits :
  (a) la fin de la courbe hybride PKPD (`work.lastAdvancedPredictionCurves.hybrid`), **jamais
  publiée ni stockée** ; (b) la fin du scénario retenu (`lastScenarioProjection.scenarioBest`),
  republié dans `predBGs.UAM` après remappage ; (c) une valeur de réconciliation ou de plancher qui
  n'est sur aucune courbe. Règle pour l'hôte AIMI, lue en direct après le dernier
  `publishDoseTerminal` du tick : (c) ⇒ `predBg30 = null` ; scénario gagnant (terminal d'autorité
  = terminal du scénario à 0,5 mg/dL près et > PKPD) ⇒ `scenarioBest.pointsMgdl[6]` ; sinon hybride,
  seulement si sa fin vaut l'`eventualBG` PKPD à 0,5 mg/dL près ⇒ `hybrid[6]` ; sinon `null`.
  `predCurve = HOST_DEFINED` pour toutes les lignes AIMI. Conséquence : l'historique AIMI ne permet
  pas de reconstruire `predBg30` pour les ticks du cas (a) ; le bootstrap AIMI n'aura de label que
  sur une partie des lignes. Le taux de lignes sans label est à mesurer au premier import.
- **H6-1, amendement du 3 déc. 2026.** Mesure sur un téléphone : environ 20 % des lignes AIMI
  n'avaient pas de `predBg30` (`NO_PREDICTION_BG30`). Environ 80 % de ces lignes viennent d'un tick
  arrêté par une sécurité (HardBrake, LGS T1/T2) avant tout `publishDoseTerminal` : pas de
  snapshot, donc `null`. La prévision existait pourtant : `rT.eventualBG` est la fin de la courbe
  hybride du `computePkpdPredictions` du début du tick, mais `work.lastAdvancedPredictionCurves` a
  été réécrite ensuite par le pipeline de prédiction, avec d'autres entrées. Règle ajoutée, après
  les règles ci-dessus et seulement quand elles donnent `null` : chaque `computePkpdPredictions`
  garde sa série hybride (`work.lastPkpdEventualSeries`) ; si `eventualBG` vaut sa fin à 0,5 mg/dL
  près ⇒ `serie[6]`. Une valeur relevée par le clamp ou le plancher plateau n'est sur aucune
  courbe et reste `null`. Lecture seule, pour le plugin ML : aucune dose ne change.
- **H6-2 — RÉPONDU.** `predBGs` et `eventualBG` sont stockés tels quels dans `resultJson` pour SMB et
  AIMI. SMB garde au moins 13 points (IOB, COB, UAM) et 7 points (ZT) ; COB et UAM n'existent que
  quand ils participent. AIMI stocke 49 points, sans dire si le remappage a eu lieu. Après un VACUUM
  manquant de mémoire, `trimForVacuum` ne garde que 2 jours.
- **H6-3 — RÉPONDU.** Pour les deux hôtes, l'indice k vaut +5k min quel que soit le CGM (série à pas
  de 5 min ancrée sur l'heure du tick). Exceptions AIMI : séries de repli à 1 ou 3 points (⇒ null)
  et chemin T3C qui retire les NaN (décale les indices).
- **Précision SMB** : le « terme IOB » d'`eventualBG` (`naive_eventualBG + deviation`) n'est pas
  exactement la fin de `IOBpredBGs` : `predCurve = IOB` est une approximation de la courbe
  d'origine.

## 9. Décisions restantes pour l'auteur

1. H-M : **RETIRÉ (Math, 20 nov. 2026)** — le premier modèle vient d'une copie de la BDD
   existante, il est promouvable sur preuve native uniquement (§4.5). Information de
   l'utilisateur qui démarre de zéro : §5 bis.
2. Nommage des interrupteurs par hôte : **RÉSOLU (Math, 20 nov. 2026)** — préfixe
   `AIMI_ML_<HÔTE>` : pour SMB, enum `AimiMlSmbInference` / `AimiMlSmbAdjustment`, clés
   `aimi_ml_smb_inference` / `aimi_ml_smb_adjustment` ; pour AIMI, même règle avec `AIMI`.
   L'entraînement reste un interrupteur unique `aimi_ml_training`.
3. Nouvelles dépendances du module `aimi-learning` (§2.3) : **ACCORDÉES (Math, 20 nov. 2026)**.
