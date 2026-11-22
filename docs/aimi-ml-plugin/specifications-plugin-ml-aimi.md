# Plugin ML AIMI — Spécifications complètes

**Auteur : MTRDIAB**
**Date : 19 novembre 2026**
**Branche de travail : `kmp-aimi-PluginLM`** (créée par l'auteur le 19 nov. 2026, à partir de `kmp-aimi-migration-study`)
**Base d'analyse : tip `dff1b419` de `kmp-aimi-migration-study`**

Ce document consolide en un seul fichier les cinq spécifications du plugin ML
AIMI (SPEC 1 à SPEC 5) et leur consolidation (SPEC 0). Il est destiné à être
remis tel quel à l'agent d'implémentation. Rien n'y est optionnel sauf ce qui
est explicitement listé comme décision restante en fin de SPEC 0.

## Décisions arrêtées par l'auteur (19 novembre 2026)

1. **Moteur en Rust** : entraînement et inférence du plugin sont portés en Rust
   (noyau partagé téléphone / Pebble). Le classement des langages est clos.
2. **Nomenclature des clés de réglages : `aimi_ml_*`** — l'ancien préfixe
   `key_*` est abandonné pour les clés du plugin. Justification : le plugin est
   destiné à être utilisé demain par tous types d'algorithmes ; ses clés
   doivent suivre une nomenclature identifiable et propre au plugin, pas
   l'héritage du manifest actuel. Les trois clés sont donc
   `aimi_ml_inference`, `aimi_ml_adjustment`, `aimi_ml_training`
   (SPEC 5 §6 ; la décision n° 1 de la liste « Décisions restantes » de la
   SPEC 0 est ainsi RÉSOLUE en faveur de `aimi_ml_*`).
3. **Identification de l'auteur : `MTRDIAB`.** Le code du plugin est identifié
   comme celui de son auteur. Cette marque s'applique :
   - en en-tête du présent document et des documents du chantier ;
   - comme valeur d'auteur dans les métadonnées d'entraînement du format de
     modèle (section `TRAINING_META`, SPEC 3) et dans le registre des modèles
     (champ auteur, SPEC 4) ;
   - en en-tête des fichiers source créés pour le plugin (crates Rust
     `aimi-ml-*`, module `aimi-learning`, entité et DAO de la SPEC 1) ;
   - dans l'écran d'état du modèle (SPEC 5), ligne « Plugin ML AIMI — MTRDIAB ».

## Prérequis et accords nécessaires (enregistrés le 19 novembre 2026)

Pour que l'implémentation fonctionne, les accords et prérequis suivants font
partie du présent document :

1. **Chaîne Rust — accord d'installation.** Rust n'est installé sur aucune des
   machines du chantier (`cargo` et `rustup` absents du Mac). L'auteur donne
   son accord pour installer **rustup**, hors Homebrew (interdit par le
   `CLAUDE.md` du projet ; rustup s'installe sans lui), sur le Mac de
   développement, sur la machine Windows et sur les runners CI, avec les
   cibles nécessaires :
   - Android (via le NDK) : `aarch64-linux-android`, `armv7-linux-androideabi` ;
   - iOS : `aarch64-apple-ios`, `aarch64-apple-ios-sim`, `x86_64-apple-ios`.
   Sans cette installation, les lots qui portent du Rust (L2 inférence, L8
   entraînement, L9 export Pebble) ne peuvent pas démarrer ; les lots L0
   (contrats et format) et L1 (table d'échantillons) n'en dépendent pas.
2. **Dépôt des spécifications.** Les six fichiers de spécification (SPEC 0 à
   SPEC 5) et le présent document consolidé sont enregistrés dans le dépôt
   sous **`docs/aimi-ml-plugin/`**, sur la branche de travail, pour que chaque
   lot puisse citer la spec qu'il implémente.
3. **Branche de travail.** La branche dédiée au plugin, **`kmp-aimi-PluginLM`**,
   a été créée par l'auteur le 19 nov. 2026 à partir de
   `kmp-aimi-migration-study` ; tout le travail des lots s'y fait, jamais sur
   `main`.

## Périmètre rappelé

- V1 : modèle cœur sur données standard AAPS uniquement, **pas de physio**.
- Baseline déterministe toujours calculée ; ML en ajustement borné
  (tête d'écart sur labels résiduels), jamais de valeur de dose ou de basale
  complète produite par le ML.
- Table d'échantillons dédiée dans la BDD AAPS (migration additive 36 → 37).
- Bootstrap depuis l'historique BDD comme cas dominant ; voie lente réservée
  au premier installateur AAPS.
- Promotion champion/challenger avec portes ; registre des modèles ; anneau
  de retour arrière N = 3.
- La Pebble n'entraîne jamais : inférence seule, étudiant int8 distillé,
  contrats de format gelés dès la V1.

---


---

# Consolidation des cinq spécifications du plugin ML AIMI

**Rôle de ce document :** index de l'ensemble livré, harmonisation des références croisées et résolution des incohérences détectées entre chantiers. En cas de conflit entre une spec et ce document sur un point listé au §2, ce document prévaut (il tranche au nom du cadre arrêté) ; partout ailleurs, chaque spec fait foi dans son périmètre.

## 1. L'ensemble livré

| Spec | Fichier | Périmètre |
|---|---|---|
| SPEC 1 | `spec-1-jeu-donnees-amorcage-bdd.md` | Table d'échantillons `aimiMlSamples` (migration 36 → 37), schéma de features V1 F01–F20, reconstruction bootstrap, filtres F1–F10, contextes C1–C6 |
| SPEC 2 | `spec-2-entrainement-rust.md` | Pipeline d'entraînement Rust (notebook corrigé), 3 crates, FFI, orchestration, journal d'entraînement, gel de la distillation |
| SPEC 3 | `spec-3-format-modele.md` | Format binaire neutre versionné (enseignant float / étudiant int8), conformité, trois lecteurs |
| SPEC 4 | `spec-4-test-modele-porte-activation.md` | Protocole de validation en 6 étapes, registre `model_registry.json`, machine à états, porte d'activation, surveillance |
| SPEC 5 | `spec-5-implementation-plugin-aaps.md` | Intégration fichier par fichier dans le plugin AAPS, réglages, parcours d'activation, lots L0–L9 |

## 2. Harmonisations (conflits détectés et résolus)

**H-A — Nombre de features V1 : N = 20.** La SPEC 1 a figé et numéroté le schéma de features : **F01–F20 (20 features)**. La SPEC 3 avait chiffré à 21 (gabarit du `SmbRefinementFeatureSchema` absorbé, qui inclut des entrées physio/mode/causales hors V1) et la SPEC 2 était paramétrique en N. **Règle : N = 20 partout.** Conséquences : architecture enseignant V1 = **20 → 16 → 8 → 1**, soit **481 paramètres** (16·20 + 161) ; tailles d'artefact recalculées au §3 ; la suite de conformité de la SPEC 3 §(e) compte 20 vecteurs unitaires.

**H-B — Architecture de l'enseignant : celle de la SPEC 2.** La SPEC 3 §B.3 proposait 21→32→16→1 « pour le chiffrage » ; la SPEC 2, propriétaire de l'entraînement, a tranché **N → 16 → 8 → 1, LeakyReLU(α = 0,01)**. Le format (SPEC 3) **déclare** l'architecture, il ne la fige pas : aucun changement de format. Le LeakyReLU de l'enseignant s'encode en `PRELU` avec **un alpha partagé par couche** (`prelu_alpha_count = 1`, alpha = 0,01) ; les lecteurs doivent accepter `prelu_alpha_count = 1` comme « alpha partagé » quelle que soit la largeur de la couche (la SPEC 3 ne le prévoyait que pour `out_dim = 1` — précision ajoutée).

**H-C — Activation de l'étudiant : RELU, pas LeakyReLU.** La SPEC 2 §5 décrivait l'étudiant comme « denses + LeakyReLU » ; l'arithmétique entière de la SPEC 3 §B.5 ne définit que RELU après requantification (une pente négative non unitaire exigerait un second multiplicateur par couche). **Règle : la distillation (lot Pebble) entraîne l'étudiant en RELU.** Architecture de référence de l'étudiant : **M → 16 → 8 → 1**, où M = nombre de features du sous-ensemble montre (M ≤ 20), positions propres à l'étudiant, correspondance par `feature_id`.

**H-D — Seuils de couverture par contexte : ceux de la SPEC 1.** La SPEC 1 définit les contextes C1–C6 et leurs seuils : **COUVERT à partir de 500 lignes de corpus et 100 labels non nuls** par contexte standard, **200 / 40 pour POST_HYPO**, classes PAUVRE et ABSENT en dessous. La SPEC 4 avait posé ses propres chiffres (≥ 200 ticks, ≥ 30 labels) : ils sont **supersédés**. Le mécanisme de la SPEC 4 reste en vigueur tel quel : facteur de cap dans la composition **1,0 (COUVERT) / 0,5 (PAUVRE) / 0,0 (ABSENT)**, appliqué aux classes de la SPEC 1.

**H-E — Noms de la couche données : ceux de la SPEC 1.** Table **`aimiMlSamples`**, entité et DAO **`AimiMlSampleDao`** (11 méthodes signées, pas d'`@Update` générique). Les noms conventionnels supposés par la SPEC 5 (`SmbSampleDao`/`SmbSampleEntity`) sont remplacés par ceux-ci ; les composants de la SPEC 5 (`SmbSampleBuffer`, `SmbSampleWriter` dans `aimi-learning`) sont inchangés.

**H-F — Événement de régime : définition opératoire de la SPEC 2.** Changement relatif **≥ ±10 % sur ISF, ratio glucides (IC) ou profil basal**, changement de pompe, ou changement de capteur ; lavage de 6 h après l'événement ; exclusion (pas de dépondération) des lignes hors régime courant. Le libellé du cadre initial mentionnait DIA/ISF/IC : la DIA n'est pas retenue comme déclencheur autonome (elle agit via l'IOB et la baseline, déjà capturés par les lignes), le basal est ajouté. La SPEC 1 porte l'événement en ligne (`regimeFlags`), la SPEC 5 le notifie au planificateur (`notifyRegimeChanged`), la SPEC 2 l'applique à l'entraînement, la SPEC 4 au marquage des candidats. *(Remplacé par D7-16 (SPEC 7) : la pompe et le capteur ne sont plus des événements de régime ; seuls un changement de profil permanent ≥ 10 % et un changement d'hôte ou de version de la formule de base coupent un régime.)*

**H-G — Le port d'inférence Kotlin n'est pas un forward Kotlin.** La SPEC 3 §D.2 tranche : le Kotlin ne contient aucun forward (lecture seule, diagnostic). Le port de la SPEC 5, `AimiSmbRefiner.refineDelta(model: ModelRef, features: SmbFeatureVector): Float?` dans `aimi-contracts`, est un **seam** dont l'unique implémentation est l'adaptateur FFI vers `aimi_ml_predict_residual` (SPEC 2). Si le noyau Rust ne charge pas : le port retourne `null` en permanence, l'ajustement vaut 0, la dose est la baseline pure (SPEC 3 §D.2 et SPEC 5 §a.3, concordants).

**H-H — Précisions d'inférence.** Deux tolérances distinctes, non contradictoires : entre moteurs **f32** conformes, la conformité est **≤ 1 ULP** (SPEC 3 §e) ; entre le calcul d'entraînement **f64** et l'inférence **f32** servie, l'écart maximal toléré est **0,001 U**, mesuré à l'étape 12 de la SPEC 2 et journalisé (`inference_f32_max_abs_diff_U`, drapeau `f32_check_failed` lu par la SPEC 4).

**H-I — Correction d'inventaire (SPEC 1 §2.4).** `maxIob` au tick **est** récupérable au bootstrap : `profileJson.$.max_iob` (renseigné par `OapsProfileAimi.max_iob` ← `getMaxIOBAllowed()`). En revanche `maxSMB` historique n'existe nulle part par tick : `maxSmbU` bootstrap = **NULL définitivement**, et le filtre de saturation F7 fonctionne par proxy borné (défaut 1,0 U des préférences), avec sous/sur-détection assumées et écrites dans la SPEC 1.

**H-J — Lecture du label (revue du 19 nov. 2026, point 1).** La SPEC 2 ne lit jamais `deliveredSmbU` : le label d'un run est `labelSmbU`, lu avec la sémantique `labelKind` du run (SPEC 2, étape 5). Un run est homogène en (`labelKind`, `baselineFormulaVersion`) ; DECIDED et DELIVERED ne sont jamais mélangés dans un même run. Le compteur `label_missing_delivered_excluded` est remplacé par `label_missing_excluded`.

**H-K — Validation d'entraînement au bootstrap (revue du 19 nov. 2026, point 2).** La validation et le held-out **d'entraînement** (SPEC 2, étape 8) sont natifs par priorité, mais admettent les lignes `RECONSTRUCTED_BDD` quand les natives étiquetées sont inférieures à 500 — sans quoi tout run bootstrap mourrait en `DONNEES_INSUFFISANTES`. `RECONSTRUCTED_TREATMENTS` n'y est jamais admis. Cette admission ne vaut pas pour les portes de promotion (H-L).

**H-L — Deux baselines, une seule promouvable (revue du 19 nov. 2026, point 3 — le plus grave).** La SPEC 1 §3.6 définissait la baseline du résidu comme une formule proxy sans plafond ni intervalle, et la faisait appliquer aussi au natif « pour rester comparable » : c'était une erreur de conception. Corrigé : la formule est un **proxy des seules lignes reconstruites** (`baselineFormulaVersion = 1`) ; les lignes natives portent la **baseline réelle de l'exécuteur** post-L6 (`baselineFormulaVersion = 2`, `EXECUTOR_V1`, écrite par la SPEC 5). Conséquences gravées : le corpus proxy sert au criblage et à la vérification de la chaîne ; les portes de la SPEC 4 et le véto hypo ne s'évaluent de façon contraignante que sur des lignes `EXECUTOR_V1` (au registre, l'évidence proxy est marquée `evidenceKind = PROXY`, le véto rétrospectif bootstrap pur est `NOT_EVALUABLE_PROXY`) ; la règle `|y| > 1,0 U` compte ses exclusions proxy séparément (`label_proxy_outlier_excluded`), l'écart formule/exécuteur y étant la cause dominante ; le cap d'ajustement est toujours calculé sur la baseline exécuteur au tick d'application.

**H-M — Le candidat bootstrap n'est pas promouvable (revue du 19 nov. 2026, point 1 — choix (a)).** Le candidat bootstrap apprend « décidé − formule proxy » ; le shadow le mesurerait sur « pré-caps − baseline exécuteur » : deux cibles différentes, échec quasi certain aux portes natives, et la SPEC 2 ne définit aucun démarrage à chaud (poids He neufs à chaque run, runs homogènes). Choix (a) retenu pour la V1, honnête et sans rien inventer : le bootstrap sert au **criblage et à la vérification de bout en bout de la chaîne**, et ses candidats sont marqués `promotionEligible = false` (registre SPEC 4). Le premier candidat promouvable vient d'un run 100 % natif : ~2 000 lignes étiquetées (≈ 7 jours de capture) plus un held-out de promotion de 7 jours exclu de l'entraînement, soit un premier candidat natif vers le jour 14, puis le shadow B2 (en pratique ~6 jours, voir H-O) — première activation réaliste ≈ 3 semaines après le démarrage de la capture native. Le démarrage à chaud (b) reste une piste post-V1, à définir comme mécanisme à part entière si le besoin se démontre.

**H-N — Le label natif est PRE_CAP et nettoyé de la sortie du modèle (revue du 19 nov. 2026, point 2).** Un label `DELIVERED` contenait deux contaminations : l'effet des caps terminaux (le modèle aurait appris à anticiper les réductions de `FinalizeAndCapSmb`, que les gardes appliquent ensuite une seconde fois — double réduction, contraire au principe « doser tôt ») et, en phase ACTIVE, l'ajustement `a(t)` du modèle lui-même (boucle de renforcement). Corrigé : le label natif devient **`PRE_CAP`** (composition décidée avant les caps terminaux, capturée par la SPEC 5 ; le délivré réel reste en `deliveredSmbU` pour l'audit), et la SPEC 2 construit le label d'entraînement natif comme `labelSmbU − a(t)`, `a(t)` étant l'ajustement appliqué journalisé dans `predictedActiveU` ; une ligne d'origine ML sans `a(t)` journalisé est exclue (`label_ml_unadjustable_excluded`). L'énumération `LabelKind` devient {`DECIDED`, `PRE_CAP`} et le `label_definition` du journal suit le couple du run.

**H-O — Durée réelle du shadow B2 (revue du 19 nov. 2026, reste mineur).** L'étape 1 des portes exige 1 500 ticks natifs éligibles en held-out ; 3 jours de shadow n'en donnent que ~860. La condition de volume gouverne donc : shadow B2 ≥ ~6 jours en pratique, les 3 jours n'étant qu'un plancher calendaire. Écrit dans le tableau B2 → B3 de la SPEC 4.

## 3. Tailles d'artefact recalculées (N = 20, architectures H-A/H-B/H-C)

| Section | Enseignant V1 (20→16→8→1, 481 param.) | Étudiant V1 (M→16→8→1, à M = 20) |
|---|---|---|
| En-tête fixe | 48 | 48 |
| `FEATURE_SCHEMA` (8 + 8 + M×40) | 816 | 816 |
| `ARCHITECTURE` | 64 | 64 |
| `NORMALIZATION` (8 + 4 + M×8) | 172 | 172 |
| `WEIGHTS` | 1 948 (8 + 16 + 481×4) | 676 (8 + 16 + 96 + 456 + 100) |
| `TRAINING_META` | 136 | 136 |
| `STUDENT_LINK` | — | 72 |
| `INTEGRITY` | 24 | 24 |
| **Total** | **3 208 octets (~3,1 Ko)** | **2 008 octets (~2,0 Ko)** |

## 4. Points qui restent de vraies décisions pour Math

Les specs ont tout tranché sauf les points suivants (le reste est définition, pas arbitrage) :

1. **Préfixe de stockage des trois clés de réglages** (SPEC 5 §6) : `aimi_ml_inference` / `aimi_ml_adjustment` / `aimi_ml_training` (choix de la spec, préfixe moderne) contre l'ancien préfixe `key_*` encore présent dans le manifest. Cosmétique mais irréversible une fois des utilisateurs dessus.
2. **Budget de l'export du corpus** pour le package de support (SPEC 5 §1.5.2) : **RÉSOLU (Math, 19 nov. 2026)** — fenêtre glissante des dernières **48 h au maximum** (24 h en variante légère), comme l'export actuel ; jamais le corpus entier.
3. **Multiplicateur comportemental du cap** (SPEC 5 §6) : **RÉSOLU (Math, 19 nov. 2026)** — retrait confirmé du chemin V1. Priorité à l'évaluabilité : un cap modulé par le profil comportemental fausserait les mesures des portes et du shadow ; on évalue d'abord avec le cap constant de la SPEC 4, et on verra ensuite ce qu'on adapte dans le code. Tout retour post-V1 sera un paramètre explicite de la SPEC 4, jamais un héritage silencieux.
4. **Plafond de la rampe d'activation** (SPEC 4 §c) : **RÉSOLU (Math, 19 nov. 2026)** — plafond général **0,15 U / 50 % validé** (paliers 0,05/25 % → 0,075/37,5 % → 0,1125/50 % → 0,15/50 %), **avec extension montée agressive** : au palier 3, dans les contextes « montée non annoncée » et « correction d'hyper » (SPEC 1), le terme absolu passe à **0,50 U**, le terme relatif et les caps de l'exécuteur inchangés. Le plafond ne doit pas être trop limitant quand la montée est agressive ; la valeur 0,50 U est établie sur le corpus réel de l'auteur (SPEC 4 : en montée agressive, médiane des doses délivrées 0,38 U, un cap de 0,15 U aurait borné 23,5 % des ticks, 0,30 U encore 19,7 %).

## 5. Limites globales (non vérifié, toutes specs confondues)

- **Aucun code Rust n'existe dans l'arbre** (ni `.rs`, ni `Cargo.toml`) : crates, ABI FFI, XCFramework et budgets de temps/mémoire sont des définitions à implémenter, pas des faits mesurés.
- L'arbre extrait `~/scratch-aimi-tip` n'a pas de `.git` : la branche et le tip `dff1b419` sont pris de la consigne ; tous les chemins et lignes cités, eux, ont été constatés dans l'arbre par les auteurs des specs.
- Aucune mesure sur appareil : temps d'entraînement réel, énergie, budgets Pebble (RAM, validation < 5 ms) et comportement BLE restent à valider sur cible.
- Le harnais de rejeu différentiel « baseline + candidat » n'existe pas dans l'arbre (`DualEngineSimulator` compare AIMI à OpenAPS SMB) : il est à construire (SPEC 4).
- `AimiModelBundle` ne porte aujourd'hui que l'UAM : l'identifiant de modèle cœur Rust dans les captures du testkit dépend du contrat SPEC 3/SPEC 5 (`ModelRef`), à créer.
- Hypothèses propres à chaque spec : SPEC 1 H1–H9 (dont complétude de `runningModes` et stabilité des anciens `profileJson`), SPEC 2 H1–H6 (dont l'absence de mesure d'énergie — budget exprimé en temps mural/CPU).


---

# SPEC 1 — Plugin ML AIMI : jeu de données d'amorçage depuis la BDD AAPS

**Statut :** spécification normative, prête à implémenter. Aucune option n'est laissée ouverte :
chaque « tranche » ci-dessous est une décision. Les renvois « SPEC 2/3/4/5 » désignent les
spécifications sœurs (entraînement, format de modèle, portes d'activation, intégration temps réel) ;
elles sont référencées, jamais redéfinies ici.

**Base de code de référence :** arbre extrait `~/scratch-aimi-tip`, branche
`kmp-aimi-migration-study` @ tip `dff1b419`. Inventaire de référence :
`inventaire-bdd-aaps.md` (même dossier), qui fait foi pour les tables et les JSON d'`apsResults`,
sauf correction explicite signalée §2.4 (le `max_iob`).

**Cadre rappelé (non rouvert) :** moteur Rust ; V1 sur données standard AAPS, sans physio ;
baseline déterministe toujours calculée ; ML en ajustement borné (cap ±min(0,05 U ; 25 %)) ;
table d'échantillons dédiée dans la BDD AAPS, migration additive Room 36 → 37 ; échantillon
auto-suffisant résolu à +30 min ; bootstrap = cas dominant (~3 mois d'`apsResults`) ;
label bootstrap = **DECIDED** (`resultJson.units`, même ligne, aucun rapprochement temporel) ;
TDD toujours recalculée depuis les traitements, jamais depuis `totalDailyDose` seule.

**Conventions d'unités (figées pour toute la spec) :** glycémies en mg/dL ; deltas en
mg/dL/5 min ; insulines en U ; TDD/h en U/h ; durées d'intervalle en minutes ; timestamps en
epoch millisecondes (ms). Aucune conversion mmol/L n'existe dans la table.

---

## 1. Schéma de features V1 (figé, numéroté)

Le vecteur de features V1 compte **exactement 20 features**, dans cet ordre. L'ordre est
contractuel : SPEC 2 et SPEC 3 consomment les colonnes par nom, mais l'export d'entraînement
les émet dans l'ordre F01…F20. Toute évolution = `schemaVersion` 2 et nouvelle spec.

| N° | Nom logique | Colonne (§2) | Définition |
|---|---|---|---|
| F01 | `bg` | `bgMgdl` | Glycémie du tick. |
| F02 | `delta` | `deltaMgdl5m` | Delta 5 min du tick (sémantique `DeltaCalculator`, §3.4). |
| F03 | `shortAvgDelta` | `shortAvgDeltaMgdl5m` | Delta moyen court. |
| F04 | `longAvgDelta` | `longAvgDeltaMgdl5m` | Delta moyen long. |
| F05 | `iob` | `iobU` | Insuline active totale au tick (bolus + basale). |
| F06 | `cob` | `cobG` | Glucides actifs au tick, en grammes. |
| F07 | `targetBg` | `targetBgMgdl` | Cible glycémique effective du tick (profil plafonné par cible temporaire). |
| F08 | `variableSens` | `variableSensMgdlPerU` | Sensibilité variable du tick (produit du calcul de boucle). |
| F09 | `sensitivityRatio` | `sensitivityRatio` | Ratio autosens du tick (1,0 = neutre). |
| F10 | `tdd7dPerHour` | `tdd7dPerHour` | TDD moyenne 7 jours glissants ÷ 24 (formule §3.5). |
| F11 | `tdd2dPerHour` | `tdd2dPerHour` | TDD moyenne 2 jours glissants ÷ 24 (formule §3.5). |
| F12 | `tddDailyPerHour` | `tddDailyPerHour` | TDD du dernier jour calendaire local complet ÷ 24 (formule §3.5). |
| F13 | `tdd24hPerHour` | `tdd24hPerHour` | TDD 24 h glissantes ÷ 24 (formule §3.5). |
| F14 | `hourOfDay` | `hourOfDay` | Heure locale du tick, 0–23, depuis `timestamp + utcOffset`. |
| F15 | `isWeekend` | `isWeekend` | 1 si samedi ou dimanche local, 0 sinon. |
| F16 | `lastCarbAgeMin` | `lastCarbAgeMin` | Minutes depuis la dernière entrée `carbs` ≤ tick ; NULL si aucune dans les 6 h précédentes (l'absence n'est pas 0). |
| F17 | `profileIsf` | `profileIsfMgdlPerU` | ISF du **profil figé du run** à l'heure du tick (pas la sensibilité variable). |
| F18 | `profileIc` | `profileIcGPerU` | Ratio glucides/insuline du profil figé du run à l'heure du tick, g/U. |
| F19 | `profileBasal` | `profileBasalUPerH` | Basale du profil figé du run à l'heure du tick, U/h. |
| F20 | `profileDia` | `profileDiaHours` | DIA du profil figé du run, en heures. |

**Exclusions explicites du schéma V1** (présentes dans les corpus historiques, volontairement
absentes) : les 5 drapeaux de tendance (`accelerating_up`, etc. — règles redérivables des
deltas par SPEC 2 si besoin, non stockées), `futureCarbs`, toutes les colonnes physio
(steps, heart rate, tags de notes — hors V1), et tout état interne AIMI (latents, modes
patient, scores causaux — non présents en BDD, cf. inventaire §3.1).

---

## 2. (a) Table d'échantillons

### 2.1 Nom, nature, style

- **Nom de table : `aimiMlSamples`**, constante `TABLE_AIMI_ML_SAMPLES = "aimiMlSamples"`
  ajoutée à `database/impl/src/commonMain/kotlin/app/aaps/database/entities/TableNames.kt`
  (style : camelCase, comme `apsResults`, `glucoseValues`).
- **Entité : `AimiMlSample`**, fichier
  `database/impl/src/commonMain/kotlin/app/aaps/database/entities/AimiMlSample.kt`.
- **Nature : entité simple, NON traçable.** Elle implémente `DBEntry` + `DBEntryWithTime`
  uniquement — précédent direct : `PreferenceChange`
  (`database/impl/.../entities/PreferenceChange.kt`) et `UserEntry`. Elle n'implémente pas
  `TraceableDBEntry` : pas de `version`/`dateCreated`/`isValid`/`referenceId`, pas
  d'`InterfaceIDs` embarqué. Justification : un échantillon est une donnée **dérivée et
  régénérable** (bootstrap) ou **append-only** (natif) ; il n'est ni synchronisé vers
  Nightscout, ni modifié par historique/versioning. Le versioning utile est porté par les
  colonnes métier `schemaVersion`, `reconstructionVersion`, `baselineFormulaVersion`.
  Le DAO est donc un `@Dao` autonome (précédent : `PreferenceChangeDao`), pas un
  `TraceableDao`.
- **Aucune clé étrangère.** En particulier pas de FK vers `apsResults` : la purge
  d'`apsResults` (routine ou VACUUM) ne doit jamais cascader sur les échantillons ;
  `apsResultId` est une référence informative, pas une contrainte.
- **Énumérations stockées en `TEXT`** (nom de constante), convertisseurs Room ajoutés à
  `database/impl/src/commonMain/kotlin/app/aaps/database/Converters.kt` selon le patron
  existant (`fromBolusType`/`toBolusType`, etc.) : `Provenance`, `Phase`, `DecisionOrigin`,
  `LabelKind`, `ContextCode`.

### 2.2 Colonnes — définition complète

Types SQL : `INTEGER` (Room `Long`/`Int`/`Boolean`), `REAL` (Room `Double`/`Int` pour les
drapeaux 0/1), `TEXT` (Room `String`/énumérations). « NN » = NOT NULL.

#### Bloc identité et temps

| # | Colonne | SQL | Kotlin | Nul. | Justification / défaut |
|---|---|---|---|---|---|
| 1 | `id` | INTEGER PK AUTOINCREMENT | `Long = 0` | NN | Clé technique Room, patron de toutes les entités. |
| 2 | `timestamp` | INTEGER | `Long` | NN | Timestamp du tick (epoch ms). Pour un run : `apsResults.timestamp`. Pour le mode dégradé : timestamp de la lecture `glucoseValues` retenue comme tick (§3.7). |
| 3 | `utcOffset` | INTEGER | `Long = defaultUtcOffset(timestamp)` | NN | Patron de toutes les entités horodatées (`entities/UtcOffsets.kt`) ; rend F14/F15 et le jour calendaire de F12 reconstructibles sans ambiguïté, DST comprise. |
| 4 | `apsResultId` | INTEGER | `Long? = null` | **NULL autorisé** | `apsResults.id` du run source. NULL **ssi** `provenance = RECONSTRUCTED_TREATMENTS` (aucun run n'existe pour ce tick synthétisé). Jamais 0 : 0 n'est pas un id valide. |
| 5 | `algorithm` | TEXT | `String? = null` | **NULL autorisé** | Valeur de `apsResults.algorithm` (`AIMI`, `SMB`, …). NULL ssi mode dégradé (pas de run). Conservé pour audit : seuls les runs `AIMI` entrent au corpus (§3.2, étape R4), mais la colonne prouve pourquoi une ligne native future d'un autre algorithme serait exclue. |

#### Bloc gouvernance de la ligne

| # | Colonne | SQL | Kotlin | Nul. | Justification / défaut |
|---|---|---|---|---|---|
| 6 | `schemaVersion` | INTEGER | `Int = 1` | NN, défaut 1 | Version du schéma de la **ligne** (liste de features §1 + sémantique des colonnes). Vaut 1 pour toute ligne créée sous la présente spec. |
| 7 | `provenance` | TEXT | `Provenance` | NN | `NATIVE` (écrite au tick par le plugin, SPEC 5), `RECONSTRUCTED_BDD` (bootstrap depuis un run `apsResults`), `RECONSTRUCTED_TREATMENTS` (mode dégradé §3.7). Aucun défaut SQL : toute écriture la fixe explicitement. |
| 8 | `reconstructionVersion` | INTEGER | `Int? = null` | **NULL autorisé** | Version de l'algorithme de reconstruction bootstrap. NULL **ssi** `provenance = NATIVE` (rien n'a été reconstruit). Vaut **1** pour tout bootstrap produit sous la présente spec (constante `BOOTSTRAP_RECONSTRUCTION_VERSION = 1`). Toute modification d'une formule du §3 incrémente cette constante. |
| 9 | `phase` | TEXT | `Phase` | NN | `BASELINE`, `SHADOW`, `ACTIVE` : régime du plugin au moment du tick. Bootstrap : toujours `BASELINE` (le plugin ML n'existait pas). |
| 10 | `decisionOrigin` | TEXT | `DecisionOrigin` | NN | Qui a décidé la dose du tick : `HISTORICAL_LOOP` (bootstrap : la boucle historique, quelle qu'elle soit), `BASELINE` (natif, phase BASELINE : la baseline seule), `ML` (natif, phase ACTIVE : baseline + ajustement ML appliqué), `SHADOW_BASELINE` (natif, phase SHADOW : la baseline a décidé, le ML n'a que prédit), `MANUAL` (dose manuelle de l'utilisateur substituée au tick), `UNKNOWN` (mode dégradé : personne n'a « décidé » sur ce tick synthétisé). Bootstrap : `HISTORICAL_LOOP`, sauf mode dégradé : `UNKNOWN`. |
| 11 | `contextCode` | TEXT | `ContextCode? = null` | **NULL autorisé** | Contexte du tick selon la classification figée du §6.3 (`POST_HYPO`, `MEAL_ANNOUNCED`, `HYPER_CORRECTION`, `UNANNOUNCED_RISE`, `NIGHT`, `OTHER`). NULL uniquement si la classification est impossible (BG ou deltas manquants au point de ne pouvoir appliquer aucune règle — ne se produit en pratique que sur des lignes déjà exclues par F1/F8). La classification est calculée à l'écriture et figée dans la ligne. |
| 12 | `createdAtMs` | INTEGER | `Long` | NN | Instant d'écriture de la ligne (epoch ms, horloge du moment de l'import ou du tick). Distingue « quand le tick a eu lieu » (`timestamp`) de « quand l'échantillon a été produit ». |
| 13 | `resolvedAtMs` | INTEGER | `Long? = null` | **NULL autorisé** | Instant où la ligne est devenue complète (label connu + outcome résolu). NULL = ligne **en attente de résolution** (cas natif entre le tick et +45 min). Bootstrap : toujours renseigné à l'import (= `createdAtMs`), même si l'outcome est absent — l'absence d'outcome est alors définitive et portée par `outcomeBg30Mgdl = NULL` + filtre F2, pas par une attente. La purge (§2.6) ne touche jamais une ligne `resolvedAtMs IS NULL`. |

#### Bloc features F01–F20 (dans l'ordre du §1)

| # | Colonne | SQL | Kotlin | Nul. | Justification de nullabilité |
|---|---|---|---|---|---|
| 14 | `bgMgdl` (F01) | REAL | `Double` | NN | Sans BG il n'y a pas de tick : une source sans BG ne produit pas de ligne (§3). |
| 15 | `deltaMgdl5m` (F02) | REAL | `Double?` | **NULL autorisé** | Le snapshot peut manquer (`glucoseStatusJson` absent/illisible) **et** le recalcul de secours peut échouer (historique CGM insuffisant). NULL signifie « inconnu », jamais 0. Ligne alors exclue du corpus (F1 élargi, §4). |
| 16 | `shortAvgDeltaMgdl5m` (F03) | REAL | `Double?` | **NULL autorisé** | Même justification que F02 ; les trois deltas sont produits ensemble (§3.4) et sont NULL ensemble. |
| 17 | `longAvgDeltaMgdl5m` (F04) | REAL | `Double?` | **NULL autorisé** | Idem F02. |
| 18 | `iobU` (F05) | REAL | `Double?` | **NULL autorisé** | Snapshot absent des deux sources (§3.3) en mode BDD, et **toujours NULL en mode dégradé** (décision §3.7 : pas de recalcul IOB approché en bootstrap). NULL ≠ 0 : un IOB de 0,0 U est une valeur réelle fréquente et doit rester stockable. |
| 19 | `cobG` (F06) | REAL | `Double?` | **NULL autorisé** | Même régime que F05. Un COB de 0,0 g est une valeur réelle. |
| 20 | `targetBgMgdl` (F07) | REAL | `Double?` | **NULL autorisé** | Renseigné dans les deux modes (§3.3) ; NULL uniquement si ni `resultJson`/`profileJson` ni aucun `EffectiveProfileSwitch` actif n'existent — cas pathologique, ligne exclue du corpus car la baseline et le contexte HYPER sont indéfinis. |
| 21 | `variableSensMgdlPerU` (F08) | REAL | `Double?` | **NULL autorisé** | Produit du calcul de boucle : présent dans `resultJson`/`profileJson` en mode BDD, **toujours NULL en mode dégradé** (non recalculable). NULL ou ≤ 0 ⇒ baseline indéfinie (§3.6). |
| 22 | `sensitivityRatio` (F09) | REAL | `Double?` | **NULL autorisé** | Idem F08 : champ nullable du `RT` (`core/interfaces/.../aps/RT.kt` : `sensitivityRatio: Double?`). |
| 23 | `tdd7dPerHour` (F10) | REAL | `Double?` | **NULL autorisé** | NULL si la couverture traitements/profils de la fenêtre 7 j est < 95 % (§3.5) : on ne stocke pas une TDD fabriquée sur un historique troué. Les quatre TDD sont NULL ou renseignées ensemble (même moteur de recalcul), à l'exception de F12 qui peut être renseignée seule si seul le jour de la veille est complet — en pratique le moteur exige la couverture de la plus longue fenêtre utilisée et met les quatre à NULL ensemble ; voir §3.5. |
| 24 | `tdd2dPerHour` (F11) | REAL | `Double?` | **NULL autorisé** | Idem F10. |
| 25 | `tddDailyPerHour` (F12) | REAL | `Double?` | **NULL autorisé** | Idem F10. |
| 26 | `tdd24hPerHour` (F13) | REAL | `Double?` | **NULL autorisé** | Idem F10. |
| 27 | `hourOfDay` (F14) | INTEGER | `Int` | NN | Dérivé pur de `timestamp + utcOffset` (§3.3) ; toujours calculable. |
| 28 | `isWeekend` (F15) | INTEGER | `Int` | NN | 0 ou 1, dérivé pur comme F14. Stocké en `INTEGER` (pas de type booléen SQLite), patron des booléens Room de l'arbre. |
| 29 | `lastCarbAgeMin` (F16) | INTEGER | `Int?` | **NULL autorisé** | NULL = aucune entrée `carbs` dans les 6 h précédentes. 0 signifierait « glucides à l'instant du tick » : les deux sens doivent rester distincts. |
| 30 | `profileIsfMgdlPerU` (F17) | REAL | `Double?` | **NULL autorisé** | NULL si ni `profileJson` ni EPS actif ne fournissent l'ISF du bloc horaire. |
| 31 | `profileIcGPerU` (F18) | REAL | `Double?` | **NULL autorisé** | Idem F17. |
| 32 | `profileBasalUPerH` (F19) | REAL | `Double?` | **NULL autorisé** | Idem F17. |
| 33 | `profileDiaHours` (F20) | REAL | `Double?` | **NULL autorisé** | Idem F17. |

#### Bloc baseline, prédictions, bornes

| # | Colonne | SQL | Kotlin | Nul. | Justification / défaut |
|---|---|---|---|---|---|
| 34 | `eventualBgMgdl` | REAL | `Double?` | **NULL autorisé** | `resultJson.eventualBG` : entrée de la formule baseline (§3.6), conservée pour audit. Champ nullable du `RT`. Toujours NULL en mode dégradé. |
| 35 | `baselineSmbU` | REAL | `Double?` | **NULL autorisé** | Sortie de la baseline déterministe du tick (formule §3.6). NULL = baseline **indéfinie** (entrées manquantes), jamais 0 : une baseline définie qui décide de ne rien donner vaut 0,0 et doit rester distincte. |
| 36 | `baselineFormulaVersion` | INTEGER | `Int = 1` | NN, défaut 1 | Sémantique de `baselineSmbU` — deux valeurs, jamais mélangées dans un même run d'entraînement (SPEC 2, homogénéité) : **1 = `PROXY_FORMULA_V1`** (§3.6 : formule `max(0, (eventualBG − cible)/sens)`, lignes **reconstruites uniquement**) ; **2 = `EXECUTOR_V1`** (baseline réelle de l'exécuteur SMB post-L6, lignes **natives uniquement**, écrite par la SPEC 5). Le défaut 1 ne vaut que pour les lignes reconstruites ; toute ligne native porte explicitement 2. Toute évolution incrémente ; les lignes anciennes gardent leur version. |
| 37 | `adjustmentCapU` | REAL | `Double?` | **NULL autorisé** | Cap d'ajustement ML en vigueur sur ce tick : `min(0,05 ; 0,25 × baselineSmbU)` en U. NULL ssi `baselineSmbU` est NULL (cap indéfini). Si `baselineSmbU = 0,0`, le cap vaut **0,0** (renseigné, pas NULL) : le ML n'a alors aucune marge, ce qui est une information. Bootstrap : calculé à l'import par cette formule ; natif : recalculé à l'écriture par SPEC 5 avec la même formule. |
| 38 | `predictedActiveU` | REAL | `Double?` | **NULL autorisé — sémantique gravée** | **Ajustement du modèle actif effectivement appliqué à ce tick : `a(t)`, après clamp et facteur de couverture, en U** (pas une dose : la contribution propre du ML à la composition). C'est la valeur que la SPEC 2 retranche du label natif pour empêcher le modèle de s'entraîner sur sa propre sortie. **NULL signifie « pas de modèle actif » et ne doit jamais être lu comme 0.** Bootstrap et phases BASELINE/SHADOW : toujours NULL. |
| 39 | `activeModelId` | TEXT | `String? = null` | **NULL autorisé** | Identité du modèle actif (format défini par SPEC 3). NULL ssi `predictedActiveU` est NULL. Les deux colonnes sont renseignées ou NULL ensemble — invariant vérifié à l'écriture. |
| 40 | `predictedShadowU` | REAL | `Double?` | **NULL autorisé** | Prédiction du modèle **candidat en shadow** pour ce tick. NULL = aucun candidat en évaluation sur ce tick (cas bootstrap et hors phase SHADOW). Même interdiction de lecture « NULL = 0 » que la colonne 38. |
| 41 | `shadowModelId` | TEXT | `String? = null` | **NULL autorisé** | Identité du candidat shadow (format SPEC 3). NULL ssi `predictedShadowU` est NULL. |
| 42 | `maxIobU` | REAL | `Double?` | **NULL autorisé** | Borne IOB en vigueur au tick. Bootstrap : récupérable, voir §2.4. NULL si la source est absente (mode dégradé : toujours NULL). |
| 43 | `maxSmbU` | REAL | `Double?` | **NULL autorisé** | Borne SMB **effective** en vigueur au tick. Bootstrap : **toujours NULL** (non persistée par tick, §2.4) — c'est précisément pour cela que le filtre F7 (§4) est un marquage par proxy et non un test exact. Natif : SPEC 5 écrit la borne effective finale du tick. |
| 44 | `smbIntervalMin` | INTEGER | `Int?` | **NULL autorisé** | Intervalle SMB du profil figé du run (`profileJson.SMBInterval`, préférence `ApsMaxSmbFrequency` figée au tick). Sert au filtre d'ombre F6. NULL si `profileJson` absent ; F6 applique alors le repli chiffré du §4. Toujours NULL en mode dégradé. |

#### Bloc label et outcome

| # | Colonne | SQL | Kotlin | Nul. | Justification / défaut |
|---|---|---|---|---|---|
| 45 | `labelSmbU` | REAL | `Double?` | **NULL autorisé — sémantique gravée (§5)** | Le label d'entraînement : SMB **décidé** du tick. NULL = label **absent/inconnu** ; 0,0 = décision explicite de ne rien donner. Les deux sont des informations opposées et ne doivent jamais être confondus. |
| 46 | `labelKind` | TEXT | `LabelKind` | NN, défaut `'DECIDED'` | Sémantique du label — deux valeurs en V1 : `DECIDED` (bootstrap : dose décidée du run source, `resultJson.units`) et **`PRE_CAP`** (natif : composition décidée **avant les caps terminaux** — avant `FinalizeAndCapSmb` et avant les limites d'enactment de la pompe ; décision de la revue du 19 nov. 2026, point 2 : un label post-caps apprendrait au modèle à anticiper les réductions des gardes, qui les appliqueraient ensuite une seconde fois). La dose réellement délivrée n'est **pas** un labelKind : elle vit dans `deliveredSmbU`, à titre d'audit. Toute ligne porte sa sémantique ; un entraînement (SPEC 2) ne mélange jamais deux sémantiques. |
| 47 | `deliveredSmbU` | REAL | `Double?` | **NULL autorisé** | SMB réellement délivré rapproché des `boluses` de type `SMB`. **Bootstrap : toujours NULL** — le cadre arrêté interdit tout rapprochement temporel à l'import bootstrap (le label est DECIDED, même ligne). La colonne existe pour le natif (SPEC 5 peut la renseigner à la résolution) et pour les audits décidé-vs-délivré ultérieurs. NULL = « non rapproché », pas « 0 délivré ». |
| 48 | `outcomeBg30Mgdl` | REAL | `Double?` | **NULL autorisé** | BG réalisé à +30 min selon la règle de résolution du §3.8 (fenêtre d'acceptation 20–45 min, patron `SmbTrainingRowBuffer`). NULL = outcome **inobservable** (fenêtre vide) ; la ligne est conservée et exclue du corpus par F2. Un outcome NULL n'est jamais remplacé par une valeur périmée. |
| 49 | `outcomeTimestampMs` | INTEGER | `Long?` | **NULL autorisé** | Timestamp réel de la lecture retenue comme outcome. NULL ssi `outcomeBg30Mgdl` est NULL. Rend la résolution auditable (écart réel à +30 min toujours vérifiable : entre +20 et +45 min par construction). |

#### Bloc régime, filtres, corpus

| # | Colonne | SQL | Kotlin | Nul. | Justification / défaut |
|---|---|---|---|---|---|
| 50 | `regimeFlags` | INTEGER | `Int = 0` | NN, défaut 0 | Masque de bits de **régime** (§2.3). Marque, n'exclut jamais à lui seul (sauf bit lu par un filtre qui le dit explicitement). |
| 51 | `exclusionFlags` | INTEGER | `Int = 0` | NN, défaut 0 | Masque de bits des filtres bootstrap/natifs ayant frappé la ligne (§4 : bit *i* = filtre F*i*). 0 = aucun filtre. Conservé à vie de la ligne : l'exclusion est auditable et réversible par re-dérivation, jamais par effacement. |
| 52 | `inResidualCorpus` | INTEGER | `Int = 0` | NN, défaut 0 | 1 ssi la ligne appartient au corpus résiduel (label connu, baseline définie, outcome résolu, aucun filtre d'exclusion F1–F6/F8–F10). Dérivé de `exclusionFlags` + présence label/baseline/outcome par la règle du §4.11 ; stocké pour que l'extraction du corpus soit une requête indexée triviale et que le rapport de couverture (§6) soit reproductible. |

**Total : 52 colonnes.** Aucune colonne physio, aucun JSON, aucun texte libre : la ligne est
entièrement scalaire et auto-suffisante (features + baseline + label + outcome + gouvernance),
conformément au cadre « échantillon auto-suffisant résolu à +30 min ».

### 2.3 Masque `regimeFlags` (figé)

| Bit | Valeur | Nom | Règle de pose (bootstrap) |
|---|---|---|---|
| 0 | 1 | `PROFILE_SWITCH_NEAR` | Un `EffectiveProfileSwitch` démarre dans [tick − 30 min, tick + 30 min]. |
| 1 | 2 | `PUMP_EVENT_NEAR` | Un `TherapyEvent` de type `CANNULA_CHANGE`, `INSULIN_CHANGE`, `PUMP_BATTERY_CHANGE`, `TUBE_CHANGE`, `RESERVOIR_EMPTY` ou `OCCLUSION` dans [tick − 30 min, tick + 30 min]. (Types vérifiés dans `database/impl/.../entities/TherapyEvent.kt`.) |
| 2 | 4 | `SENSOR_EVENT_NEAR` | Un `TherapyEvent` de type `SENSOR_CHANGE`, `SENSOR_STARTED` ou `SENSOR_STOPPED` dans [tick − 30 min, tick + 30 min]. |
| 3 | 8 | `TEMP_TARGET_ACTIVE` | Un `TemporaryTarget` actif au tick (cible effective ≠ cible de profil). |
| 4 | 16 | `IOB_SATURATION_SUSPECTED` | Proxy de censure par `maxIob` du filtre F7 (§4) : marqué, jamais excluant. |
| 5 | 32 | `SMB_SATURATION_SUSPECTED` | Proxy de censure par `maxSMB` du filtre F7 (§4) : marqué, jamais excluant. |

**Décision sur le marqueur de régime : il est retenu**, sous forme de masque entier unique
plutôt que de colonnes booléennes : les événements profil/pompe/capteur sont des covariables
de dérive que SPEC 2 doit pouvoir exclure ou pondérer sans ré-import, et leur coût est de
8 octets par ligne. Les bits 6+ sont réservés ; toute pose nouvelle exige une révision de spec.

### 2.4 Correction à l'inventaire : `maxIob` est récupérable, `maxSMB` ne l'est pas

L'inventaire (§2, colonnes 37–38) classe `maxIob` et `maxSMB` « manquantes » en BDD. Vérification
dans l'arbre au tip `dff1b419` :

- **`max_iob` est présent dans `profileJson`.** `OapsProfileAimi`
  (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/OapsProfileAimi.kt`)
  déclare `var max_iob: Double`, et `OpenAPSAIMIPlugin`
  (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/OpenAPSAIMIPlugin.kt`,
  construction de l'`OapsProfileAimi`) le renseigne par
  `constraintsChecker.getMaxIOBAllowed().value()` — c'est la borne **effective au tick**
  (préférence + contraintes), sérialisée dans `apsResults.profileJson` par
  `APSResult.toDb()` (`database/persistence/.../converters/APSResultExtension.kt`).
  ⇒ `maxIobU` bootstrap = `profileJson.$.max_iob` (§3.3).
- **`maxSMB` n'a aucun équivalent persisté par tick.** `OapsProfileAimi` ne contient aucun
  champ `maxSMB` ; la borne effective est un état mutable du tick (`AimiTickWorkingState.maxSMB`
  / `maxSMBHB`, muté par l'échelle de plafonds dans `DetermineBasalAIMI2.kt`) alimenté par les
  préférences `DoubleKey.OApsAIMIMaxSMB` (`key_openapsaimi_max_smb`, défaut 1,0 U) et
  `DoubleKey.OApsAIMIHighBGMaxSMB` (défaut 1,0 U) — valeurs **courantes seulement**, sans
  historique par tick vérifié (`preferenceChanges` : couverture des clés AIMI non établie,
  inventaire §4). ⇒ `maxSmbU` bootstrap = NULL, définitivement, et F7 travaille par proxy (§4).

### 2.5 Index et contrainte d'unicité

| Index | Définition | Pourquoi |
|---|---|---|
| `index_aimiMlSamples_timestamp_provenance` (**UNIQUE**) | `UNIQUE (timestamp, provenance)` | Idempotence d'import et d'écriture : un même tick ne peut exister qu'une fois par provenance. Un ré-import bootstrap est un no-op mesurable (compteur §6.1), pas un doublon. Le préfixe `timestamp` sert aussi toutes les lectures par fenêtre. |
| `index_aimiMlSamples_corpus_timestamp` | `(inResidualCorpus, timestamp)` | Extraction du corpus résiduel par fenêtre (entraînement SPEC 2, rapport §6) sans balayage complet. |
| `index_aimiMlSamples_phase_timestamp` | `(phase, timestamp)` | Suivi SHADOW/ACTIVE (comptages par phase et par période, portes SPEC 4). |

**Pas d'index séparé sur `timestamp` seul** : le préfixe de l'index unique le couvre.
**Pas d'index sur `apsResultId`** : aucune requête du plugin ne joint par ce chemin (la
résolution native se fait par `timestamp`, SPEC 5).

Unicité sur `(timestamp, provenance)` et non sur `timestamp` seul : une ligne `NATIVE` et une
ligne `RECONSTRUCTED_BDD` du même tick peuvent légitimement coexister (bootstrap relancé après
démarrage de la capture native sur une fenêtre chevauchante) ; elles ne se remplacent jamais
silencieusement. En revanche deux lignes de **même** provenance au même timestamp sont par
définition le même échantillon.

Conséquence pour les doublons de runs (F3, §4) : la déduplication a lieu **avant** insertion
(étape R5, §3.2) ; les runs perdants ne sont jamais insérés, seulement comptés. La contrainte
d'unicité n'a donc jamais à arbitrer entre deux runs concurrents.

### 2.6 Taille estimée et politique de purge

**Taille par ligne.** 52 colonnes scalaires : ~13 `INTEGER` (8 o), ~30 `REAL` (8 o),
~7 `TEXT` courts (énumérations, moyenne ≤ 16 o utiles + longueur), en-tête d'enregistrement
SQLite et NULL bitmap inclus : **≈ 480 octets utiles par ligne, ≈ 640 octets par ligne
index inclus** (3 index). À comparer aux ~20 Ko d'une ligne `apsResults`
(commentaire de `AppRepository.vacuumDatabase`) : la table d'échantillons coûte ~3 % de sa
source par tick.

| Horizon | Ticks théoriques (288/j) | Taille estimée (index inclus) |
|---|---|---|
| 90 j | 25 920 | ≈ 17 Mo |
| 186 j | 53 568 | ≈ 34 Mo |
| 1 an (365 j) | 105 120 | ≈ 67 Mo |
| Plafond de purge (400 j, §ci-dessous) | 115 200 | ≈ 74 Mo |

**Politique de purge (chiffrée, propre au plugin) :**

1. **Non-inscription gravée :** `aimiMlSamples` n'est ajoutée **ni** à
   `AppRepository.cleanupDatabase` **ni** à `AppRepository.trimForVacuum`
   (`database/impl/.../AppRepository.kt`). La maintenance AAPS standard (rétention
   6 × 31 j ≈ 186 j, `KeepAliveWorker`) et le rognage VACUUM (2 j) ne s'y appliquent pas.
   C'est ce qui protège le corpus du scénario de perte silencieuse décrit dans
   l'inventaire §4.3.
2. **Fenêtre conservée : 400 jours glissants** à compter de `timestamp`.
3. **Déclencheur :** tâche de purge du plugin (planification SPEC 5), exécutée au plus une
   fois par jour, au premier tick suivant 03:00 locale, et une fois à la fin de chaque
   import bootstrap. Suppression par lots de 5 000 lignes (`DELETE … WHERE timestamp < :cutoff
   AND resolvedAtMs IS NOT NULL LIMIT 5000`, répété jusqu'à épuisement), hors transaction
   longue.
4. **Jamais purgé :** (i) toute ligne `resolvedAtMs IS NULL`, quel que soit son âge — une
   ligne en attente depuis plus de 7 jours est un symptôme à signaler (compteur de santé
   SPEC 4), pas une ligne à effacer ; (ii) toute ligne de moins de 400 jours. Au-delà de
   400 jours, **toutes** les lignes résolues sont purgeables sans exception : il n'y a ni
   archive éternelle ni ligne « protégée » — la partie BDD reste régénérable tant
   qu'`apsResults` survit, et les prédictions natives de plus de 400 jours n'ont plus de
   valeur d'audit opposable.

### 2.7 Migration Room 36 → 37 — SQL exact

Style imité : `database/impl/src/commonMain/kotlin/app/aaps/database/di/DatabaseMigrations.kt`
(migrations `object : Migration(a, b)`, `connection.execSQL(...)`, backticks, `IF NOT EXISTS`,
chaque migration se termine par `dropCustomIndexes(connection)`).

Modifications d'accompagnement (nommées, implémentation SPEC 5) : `DATABASE_VERSION = 37`
dans `AppDatabase.kt` ; ajout de `AimiMlSample::class` à la liste `entities` d'`AppDatabase` ;
ajout de `aimiMlSampleDao` à `AppDatabaseDaos.kt`, à `AppDatabase` et à
`DelegatedAppDatabase.kt` ; schéma exporté `37.json` généré par Room (jamais écrit à la main) ;
ajout de `migration36to37` au tableau `databaseMigrations`.

```kotlin
private val migration36to37 = object : Migration(36, 37) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `aimiMlSamples` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `apsResultId` INTEGER, `algorithm` TEXT, `schemaVersion` INTEGER NOT NULL, `provenance` TEXT NOT NULL, `reconstructionVersion` INTEGER, `phase` TEXT NOT NULL, `decisionOrigin` TEXT NOT NULL, `contextCode` TEXT, `createdAtMs` INTEGER NOT NULL, `resolvedAtMs` INTEGER, `bgMgdl` REAL NOT NULL, `deltaMgdl5m` REAL, `shortAvgDeltaMgdl5m` REAL, `longAvgDeltaMgdl5m` REAL, `iobU` REAL, `cobG` REAL, `targetBgMgdl` REAL, `variableSensMgdlPerU` REAL, `sensitivityRatio` REAL, `tdd7dPerHour` REAL, `tdd2dPerHour` REAL, `tddDailyPerHour` REAL, `tdd24hPerHour` REAL, `hourOfDay` INTEGER NOT NULL, `isWeekend` INTEGER NOT NULL, `lastCarbAgeMin` INTEGER, `profileIsfMgdlPerU` REAL, `profileIcGPerU` REAL, `profileBasalUPerH` REAL, `profileDiaHours` REAL, `eventualBgMgdl` REAL, `baselineSmbU` REAL, `baselineFormulaVersion` INTEGER NOT NULL, `adjustmentCapU` REAL, `predictedActiveU` REAL, `activeModelId` TEXT, `predictedShadowU` REAL, `shadowModelId` TEXT, `maxIobU` REAL, `maxSmbU` REAL, `smbIntervalMin` INTEGER, `labelSmbU` REAL, `labelKind` TEXT NOT NULL, `deliveredSmbU` REAL, `outcomeBg30Mgdl` REAL, `outcomeTimestampMs` INTEGER, `regimeFlags` INTEGER NOT NULL, `exclusionFlags` INTEGER NOT NULL, `inResidualCorpus` INTEGER NOT NULL)"
        )
        connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_aimiMlSamples_timestamp_provenance` ON `aimiMlSamples` (`timestamp`, `provenance`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_aimiMlSamples_corpus_timestamp` ON `aimiMlSamples` (`inResidualCorpus`, `timestamp`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_aimiMlSamples_phase_timestamp` ON `aimiMlSamples` (`phase`, `timestamp`)")
        dropCustomIndexes(connection)
    }
}
```

Migration **purement additive** : aucune table existante n'est touchée, aucune donnée n'est
déplacée. Un échec de migration laisse la BDD en version 36 intacte.

### 2.8 Entité Room

```kotlin
package app.aaps.database.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.aaps.database.entities.interfaces.DBEntry
import app.aaps.database.entities.interfaces.DBEntryWithTime

@Entity(
    tableName = TABLE_AIMI_ML_SAMPLES,
    indices = [
        Index(value = ["timestamp", "provenance"], unique = true),
        Index(value = ["inResidualCorpus", "timestamp"]),
        Index(value = ["phase", "timestamp"])
    ]
)
data class AimiMlSample(
    @PrimaryKey(autoGenerate = true)
    override var id: Long = 0,
    override var timestamp: Long,
    override var utcOffset: Long = defaultUtcOffset(timestamp),
    var apsResultId: Long? = null,
    var algorithm: String? = null,
    var schemaVersion: Int = 1,
    var provenance: Provenance,
    var reconstructionVersion: Int? = null,
    var phase: Phase,
    var decisionOrigin: DecisionOrigin,
    var contextCode: ContextCode? = null,
    var createdAtMs: Long,
    var resolvedAtMs: Long? = null,
    // Features V1 (SPEC 1 §1, ordre F01..F20)
    var bgMgdl: Double,
    var deltaMgdl5m: Double? = null,
    var shortAvgDeltaMgdl5m: Double? = null,
    var longAvgDeltaMgdl5m: Double? = null,
    var iobU: Double? = null,
    var cobG: Double? = null,
    var targetBgMgdl: Double? = null,
    var variableSensMgdlPerU: Double? = null,
    var sensitivityRatio: Double? = null,
    var tdd7dPerHour: Double? = null,
    var tdd2dPerHour: Double? = null,
    var tddDailyPerHour: Double? = null,
    var tdd24hPerHour: Double? = null,
    var hourOfDay: Int,
    var isWeekend: Int,
    var lastCarbAgeMin: Int? = null,
    var profileIsfMgdlPerU: Double? = null,
    var profileIcGPerU: Double? = null,
    var profileBasalUPerH: Double? = null,
    var profileDiaHours: Double? = null,
    // Baseline, prédictions, bornes
    var eventualBgMgdl: Double? = null,
    var baselineSmbU: Double? = null,
    var baselineFormulaVersion: Int = 1,
    var adjustmentCapU: Double? = null,
    var predictedActiveU: Double? = null,
    var activeModelId: String? = null,
    var predictedShadowU: Double? = null,
    var shadowModelId: String? = null,
    var maxIobU: Double? = null,
    var maxSmbU: Double? = null,
    var smbIntervalMin: Int? = null,
    // Label et outcome
    var labelSmbU: Double? = null,
    var labelKind: LabelKind = LabelKind.DECIDED,
    var deliveredSmbU: Double? = null,
    var outcomeBg30Mgdl: Double? = null,
    var outcomeTimestampMs: Long? = null,
    // Régime, filtres, corpus
    var regimeFlags: Int = 0,
    var exclusionFlags: Int = 0,
    var inResidualCorpus: Int = 0
) : DBEntry, DBEntryWithTime {

    enum class Provenance { NATIVE, RECONSTRUCTED_BDD, RECONSTRUCTED_TREATMENTS }
    enum class Phase { BASELINE, SHADOW, ACTIVE }
    enum class DecisionOrigin { HISTORICAL_LOOP, BASELINE, ML, SHADOW_BASELINE, MANUAL, UNKNOWN }
    enum class LabelKind { DECIDED, PRE_CAP }
    enum class ContextCode { POST_HYPO, MEAL_ANNOUNCED, HYPER_CORRECTION, UNANNOUNCED_RISE, NIGHT, OTHER }
}
```

### 2.9 DAO minimal

Fichier `database/impl/src/commonMain/kotlin/app/aaps/database/daos/AimiMlSampleDao.kt`,
patron `PreferenceChangeDao` (interface `@Dao` autonome, `internal`).

```kotlin
package app.aaps.database.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.aaps.database.entities.AimiMlSample
import app.aaps.database.entities.TABLE_AIMI_ML_SAMPLES

@Dao
internal interface AimiMlSampleDao {

    /** Insert idempotent : retourne -1 si (timestamp, provenance) existe déjà. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(sample: AimiMlSample): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(samples: List<AimiMlSample>): List<Long>

    @Query("SELECT * FROM $TABLE_AIMI_ML_SAMPLES WHERE timestamp = :timestamp AND provenance = :provenance LIMIT 1")
    suspend fun findByTimestampAndProvenance(timestamp: Long, provenance: String): AimiMlSample?

    @Query("SELECT * FROM $TABLE_AIMI_ML_SAMPLES WHERE timestamp >= :start AND timestamp < :end ORDER BY timestamp ASC")
    suspend fun getRange(start: Long, end: Long): List<AimiMlSample>

    @Query("SELECT * FROM $TABLE_AIMI_ML_SAMPLES WHERE inResidualCorpus = 1 AND timestamp >= :start AND timestamp < :end ORDER BY timestamp ASC")
    suspend fun getResidualCorpus(start: Long, end: Long): List<AimiMlSample>

    @Query("SELECT * FROM $TABLE_AIMI_ML_SAMPLES WHERE resolvedAtMs IS NULL ORDER BY timestamp ASC")
    suspend fun getUnresolved(): List<AimiMlSample>

    /** Résolution native à +30 min (SPEC 5) : pose label délivré éventuel, outcome et clôture. */
    @Query("UPDATE $TABLE_AIMI_ML_SAMPLES SET outcomeBg30Mgdl = :outcomeBg, outcomeTimestampMs = :outcomeTimestampMs, deliveredSmbU = :deliveredSmbU, exclusionFlags = :exclusionFlags, inResidualCorpus = :inResidualCorpus, resolvedAtMs = :resolvedAtMs WHERE id = :id")
    suspend fun resolveOutcome(id: Long, outcomeBg: Double?, outcomeTimestampMs: Long?, deliveredSmbU: Double?, exclusionFlags: Int, inResidualCorpus: Int, resolvedAtMs: Long): Int

    /** Pose les prédictions du tick (SPEC 5) sans toucher au reste de la ligne. */
    @Query("UPDATE $TABLE_AIMI_ML_SAMPLES SET predictedActiveU = :predictedActiveU, activeModelId = :activeModelId, predictedShadowU = :predictedShadowU, shadowModelId = :shadowModelId WHERE id = :id")
    suspend fun updatePredictions(id: Long, predictedActiveU: Double?, activeModelId: String?, predictedShadowU: Double?, shadowModelId: String?): Int

    @Query("SELECT COUNT(*) FROM $TABLE_AIMI_ML_SAMPLES")
    suspend fun countAll(): Int

    @Query("SELECT MIN(timestamp) FROM $TABLE_AIMI_ML_SAMPLES")
    suspend fun getOldestTimestamp(): Long?

    /** Purge propre au plugin (§2.6) : lignes résolues uniquement, par lots appelés en boucle. */
    @Query("DELETE FROM $TABLE_AIMI_ML_SAMPLES WHERE timestamp < :than AND resolvedAtMs IS NOT NULL")
    suspend fun deleteResolvedOlderThan(than: Long): Int

    @Query("DELETE FROM $TABLE_AIMI_ML_SAMPLES")
    suspend fun deleteAllEntries()
}
```

Aucune méthode de mise à jour générique (`@Update`) n'est exposée : une ligne d'échantillon
ne se réécrit que par les deux chemins nommés ci-dessus (résolution, prédictions). Les
features, le label DECIDED et la baseline d'une ligne écrite sont **immuables**.


---

## 3. (b) Reconstruction bootstrap

### 3.1 Sources et sérialiseurs de référence

Les JSON d'`apsResults` se lisent avec les **mêmes sérialiseurs que le code de production**
(`database/persistence/.../converters/APSResultExtension.kt`, fonction `fromDb`) :

| Colonne `apsResults` | Type désérialisé | Fichier de définition |
|---|---|---|
| `glucoseStatusJson` | `GlucoseStatusAIMI` | `core/interfaces/.../aps/GlucoseStatusAIMI.kt` |
| `iobDataJson` | `Array<IobTotal>` (élément [0] = instant du tick) | `core/interfaces/.../aps/IobTotal.kt` |
| `mealDataJson` | `MealData` | `core/interfaces/.../aps/MealData.kt` |
| `profileJson` | `OapsProfileAimi` | `core/interfaces/.../aps/OapsProfileAimi.kt` |
| `autosensDataJson` | `AutosensResult` | `core/interfaces/.../aps/AutosensResult.kt` |
| `resultJson` | `RT` | `core/interfaces/.../aps/RT.kt` |
| `currentTempJson` | `CurrentTemp` | `core/interfaces/.../aps/CurrentTemp.kt` — **non utilisé** par la reconstruction V1 (la basale temporaire décidée n'est ni une feature ni le label). |

Règles de lecture transverses :

- **JSON illisible ≠ crash.** Le patron de production est repris : `glucoseStatusJson`
  illisible ⇒ statut glycémique perdu seul (cf. `fromDb`, branche AIMI, qui met
  `glucoseStatus` à null sur exception) ; tout autre JSON illisible est traité comme
  **absent** et suit la table de dégradation du §3.9. Exception : `resultJson` illisible ⇒
  rejet de la ligne (§3.9), car label et baseline en dépendent entièrement. Le garde-fou
  `json_valid(..., 2)` de `APSResultDao.getVariableSens` est le modèle de robustesse :
  une ligne corrompue (surrogates orphelins, cf. `withoutLoneSurrogates`) ne doit jamais
  faire échouer l'import entier.
- **Valeurs non finies = absentes.** Tout `Double` lu qui vaut `NaN` ou ±∞ est traité comme
  absent (NULL), jamais stocké. (Les JSON historiques peuvent contenir `NaN` :
  `rtJson` de production est configuré `allowSpecialFloatingPointValues = true`.)
- **`resultJson.timestamp` n'est jamais utilisé** : c'est une chaîne ISO (sérialiseur
  `RT.TimestampToIsoSerializer`) ; le timestamp de la ligne est `apsResults.timestamp`
  (epoch ms), seule source commune à tous les modes.

### 3.2 Algorithme de reconstruction — pas à pas

Constantes : `BOOTSTRAP_RECONSTRUCTION_VERSION = 1`, `BASELINE_FORMULA_V1 = 1`.

- **R1 — Fenêtre.** Calculer `[windowStart, windowEnd)` selon la règle du §6.1.
  `windowEnd = now − 45 min` (tout outcome de la fenêtre est alors observable ou
  définitivement absent). Aucun tick des 45 dernières minutes n'est importé.
- **R2 — Profondeur réelle.** Lire `MIN(timestamp)`, `MAX(timestamp)`, `COUNT(*)` d'`apsResults`
  sur la fenêtre. Si le nombre de runs `AIMI` couvre moins de 50 % des ticks théoriques
  de la fenêtre (ticks théoriques = durée fenêtre / 5 min), basculer la fenêtre entière en
  **mode dégradé** (§3.7) — jamais de mélange ligne à ligne des deux modes sur une même
  fenêtre d'import. Le mode retenu et les compteurs de profondeur entrent au rapport (§6.1).
- **R3 — Préchargement borné.** Charger en masse, jamais en boucle de requêtes par tick :
  (i) `apsResults` de la fenêtre, triés par `(timestamp, id)` croissant ;
  (ii) `glucoseValues` valides (`isValid = 1`, `referenceId IS NULL`, `value ≥ 39`) de
  `[windowStart − 7 j, windowEnd + 45 min]` — la marge basse sert aux deltas de secours et
  aux contextes, la marge haute aux outcomes ;
  (iii) `carbs` de `[windowStart − 6 h, windowEnd]` ;
  (iv) `boluses`, `temporaryBasals`, `extendedBoluses` valides de
  `[windowStart − 7 j, windowEnd]` (fenêtres TDD) ;
  (v) `effectiveProfileSwitches` : le dernier EPS ≤ `windowStart − 7 j` plus tous ceux de
  `[windowStart − 7 j, windowEnd]` ;
  (vi) `temporaryTargets`, `runningModes`, `therapyEvents` de la fenêtre élargie de ±30 min ;
  (vii) `totalDailyDoses` des jours calendaires couverts (contrôle F5 uniquement, §4).
  Toutes les lectures utilisent les DAO existants (`AppRepository`) ; aucun SQL ad hoc
  hors `json_extract` n'est nécessaire.
- **R4 — Filtrage algorithme.** Ne traiter que les runs `algorithm = AIMI`. Les autres runs
  sont comptés (`runsSkippedOtherAlgorithm`) et ne produisent aucune ligne : le corpus V1
  est un corpus AIMI, et mélanger des décisions AMA/SMB classiques polluerait le résidu.
- **R5 — Déduplication (F3).** Grouper les runs retenus par `timestamp` ; dans chaque
  groupe, seul le run de plus petit `id` est traité, les autres sont comptés
  (`duplicateRunsDropped`). Aucune ligne n'est créée pour un perdant (§2.5).
- **R6 — Extraction par run.** Pour chaque run survivant, remplir la ligne colonne par
  colonne selon la table du §3.3, dans l'ordre : identité → JSON (parse tolérant §3.1) →
  features directes → profil figé (§3.4) → deltas de secours si besoin (§3.4) → TDD (§3.5)
  → baseline (§3.6) → label (§5) → outcome (§3.8) → régime (§2.3) → contexte (§6.3) →
  filtres et corpus (§4). Si `resultJson` est absent ou illisible : **ligne rejetée**,
  compteur `rowsRejectedNoResultJson`, aucune insertion (c'est le seul rejet complet ;
  tous les autres manques dégradent la ligne, §3.9).
- **R7 — Profil figé par run.** Toutes les valeurs de profil viennent du `profileJson`
  **du run lui-même**, ou à défaut de l'EPS actif au timestamp du run — **jamais** du
  profil courant, des préférences courantes ou d'un EPS postérieur au tick. Voir §3.4.
- **R8 — Insertion idempotente.** Insérer par lots de 500 via `insertAll`
  (`OnConflictStrategy.IGNORE`). Les retours −1 sont comptés (`rowsAlreadyPresent`) :
  un ré-import ne duplique rien et ne réécrit rien.
- **R9 — Rapport.** Produire le rapport d'import du §6.1 (compteurs de filtres inclus),
  le journaliser et le conserver pour l'écran d'activation (SPEC 4 le présente ; SPEC 1
  en définit le contenu).
- **R10 — Purge post-import.** Déclencher la purge du §2.6.

Mode dégradé : R2 choisit le mode ; R3–R10 s'appliquent avec les substitutions du §3.7
(la source de ticks devient `glucoseValues`, R4/R5 sont sans objet).

### 3.3 Reconstruction colonne par colonne (mode `RECONSTRUCTED_BDD`)

Chemins JSON : `$.x` désigne le champ `x` de l'objet désérialisé correspondant.
« Priorité » = première source qui fournit une valeur finie ; les sources suivantes ne
sont consultées qu'en cas d'absence, jamais pour « corriger » la première.

| Colonne | Source exacte (priorité décroissante) |
|---|---|
| `timestamp` | `apsResults.timestamp`. |
| `utcOffset` | `apsResults.utcOffset` (déjà stocké par run ; ne pas recalculer). |
| `apsResultId` | `apsResults.id`. |
| `algorithm` | `apsResults.algorithm` (nom d'énumération). |
| `schemaVersion` | Constante 1. |
| `provenance` | Constante `RECONSTRUCTED_BDD`. |
| `reconstructionVersion` | Constante 1. |
| `phase` | Constante `BASELINE`. |
| `decisionOrigin` | Constante `HISTORICAL_LOOP`. |
| `contextCode` | Classification §6.3 appliquée à la ligne remplie. |
| `createdAtMs` | Horloge de l'import. |
| `resolvedAtMs` | = `createdAtMs`. |
| `bgMgdl` (F01) | 1) `resultJson.$.bg` ; 2) `glucoseStatusJson.$.glucose` ; 3) lecture `glucoseValues` la plus proche du tick à ±2,5 min. Si les trois manquent : impossible (le run n'existe pas sans BG en pratique) — traiter comme rejet `rowsRejectedNoResultJson` au sens du §3.9 (ligne non créée, compteur dédié `rowsRejectedNoBg`). |
| `deltaMgdl5m` (F02) | 1) `glucoseStatusJson.$.delta` ; 2) `RECALC_DELTAS_V1` (§3.4). |
| `shortAvgDeltaMgdl5m` (F03) | 1) `glucoseStatusJson.$.shortAvgDelta` ; 2) `RECALC_DELTAS_V1`. |
| `longAvgDeltaMgdl5m` (F04) | 1) `glucoseStatusJson.$.longAvgDelta` ; 2) `RECALC_DELTAS_V1`. |
| `iobU` (F05) | 1) `iobDataJson[0].$.iob` ; 2) `resultJson.$.IOB`. |
| `cobG` (F06) | 1) `mealDataJson.$.mealCOB` ; 2) `resultJson.$.COB`. |
| `targetBgMgdl` (F07) | 1) `resultJson.$.targetBG` ; 2) `profileJson.$.target_bg` ; 3) EPS actif au tick : bloc `targetBlocks` couvrant l'heure locale, plafonné par le `TemporaryTarget` actif (`lowTarget`/`highTarget` : prendre le milieu `(low+high)/2` si le bloc profil est hors de l'intervalle temporaire — en pratique AAPS ramène la cible dans l'intervalle ; la valeur retenue est `min(max(bloc, low), high)` puis, si `low ≠ high`, le milieu de l'intervalle résultant n'est **pas** appliqué : on conserve la valeur du bloc plafonnée, qui est la cible scalaire utilisée par la boucle quand aucun `resultJson` n'existe plus). |
| `variableSensMgdlPerU` (F08) | 1) `resultJson.$.variable_sens` ; 2) `profileJson.$.variable_sens`. (Même champ que `APSResultDao.getVariableSens` lit par `json_extract(resultJson, '$.variable_sens')`.) |
| `sensitivityRatio` (F09) | 1) `resultJson.$.sensitivityRatio` ; 2) `autosensDataJson.$.ratio`. |
| `tdd7dPerHour` (F10) | `TDD_TRAITEMENTS(tick − 7 j, tick) / (7 × 24)` — formule §3.5. Jamais `profileJson.$.TDD` (qui est une entrée du tick, pas un recalcul ; il peut servir de contrôle F5, pas de source). |
| `tdd2dPerHour` (F11) | `TDD_TRAITEMENTS(tick − 48 h, tick) / 48`. |
| `tddDailyPerHour` (F12) | `TDD_TRAITEMENTS(minuit local de la veille du tick, minuit local du jour du tick) / 24`. Jour calendaire selon `timestamp + utcOffset` du tick. |
| `tdd24hPerHour` (F13) | `TDD_TRAITEMENTS(tick − 24 h, tick) / 24`. |
| `hourOfDay` (F14) | Heure locale de `timestamp + utcOffset`. |
| `isWeekend` (F15) | Jour de semaine local de `timestamp + utcOffset` ∈ {samedi, dimanche} → 1, sinon 0. |
| `lastCarbAgeMin` (F16) | `(tick − max{carbs.timestamp ≤ tick}) / 60000`, entier tronqué ; NULL si aucune entrée `carbs` valide dans `[tick − 6 h, tick]`. Source : table `carbs` uniquement (`mealDataJson.$.lastCarbTime` n'est qu'un recoupement, jamais la source : il peut dater d'avant la fenêtre préchargée). |
| `profileIsfMgdlPerU` (F17) | 1) `profileJson.$.sens` ; 2) EPS actif : bloc `isfBlocks` couvrant l'heure locale du tick. |
| `profileIcGPerU` (F18) | 1) `profileJson.$.carb_ratio` ; 2) EPS actif : bloc `icBlocks` couvrant l'heure locale. |
| `profileBasalUPerH` (F19) | 1) `profileJson.$.current_basal` ; 2) EPS actif : bloc `basalBlocks` couvrant l'heure locale. |
| `profileDiaHours` (F20) | 1) `profileJson.$.dia` ; 2) EPS actif : `insulinConfiguration.insulinEndTime / 3 600 000,0`. |
| `eventualBgMgdl` | `resultJson.$.eventualBG`. |
| `baselineSmbU` | Formule `BASELINE_FORMULA_V1` (§3.6) sur `eventualBgMgdl`, `targetBgMgdl`, `variableSensMgdlPerU`. |
| `baselineFormulaVersion` | Constante 1. |
| `adjustmentCapU` | `min(0,05 ; 0,25 × baselineSmbU)` si `baselineSmbU` non NULL ; NULL sinon. |
| `predictedActiveU` / `activeModelId` | Toujours NULL (aucun modèle n'existait). |
| `predictedShadowU` / `shadowModelId` | Toujours NULL. |
| `maxIobU` | `profileJson.$.max_iob` (§2.4). NULL si `profileJson` absent. |
| `maxSmbU` | Toujours NULL (§2.4). |
| `smbIntervalMin` | `profileJson.$.SMBInterval` (entier, minutes). NULL si `profileJson` absent. |
| `labelSmbU` | `resultJson.$.units` (§5). NULL si le champ est absent du JSON. |
| `labelKind` | Constante `DECIDED`. |
| `deliveredSmbU` | Toujours NULL (aucun rapprochement à l'import, §2.2 col. 47). |
| `outcomeBg30Mgdl` | Règle de résolution §3.8 sur `glucoseValues`. |
| `outcomeTimestampMs` | Timestamp de la lecture d'outcome retenue ; NULL ssi outcome NULL. |
| `regimeFlags` | Règles du §2.3 sur EPS / `therapyEvents` / `temporaryTargets` préchargés + bits F7. |
| `exclusionFlags` / `inResidualCorpus` | Filtres §4, règle de corpus §4.11. |

### 3.4 Profil figé et deltas de secours

**Profil figé.** Le « profil du run » est, par ordre : (1) le `profileJson` du run ;
(2) l'`EffectiveProfileSwitch` **actif au timestamp du tick** (dernier EPS de
`timestamp ≤ tick` dont la fenêtre n'est pas expirée — `originalDuration = 0` = permanent ;
sinon actif jusqu'à `timestamp + originalDuration`). Les blocs (`basalBlocks`,
`isfBlocks`, `icBlocks`, `targetBlocks` : listes de `Block{ duration, amount }` /
`TargetBlock{ duration, lowTarget, highTarget }` couvrant 24 h depuis minuit local,
`entities/data/Block.kt`) se lisent à l'**heure locale du tick** (`timestamp + utcOffset`).
Il est interdit de lire le profil courant : un changement de profil postérieur au tick ne
doit jamais réécrire le passé.

**`RECALC_DELTAS_V1` (deltas depuis `glucoseValues`).** Réplique exacte de
`DeltaCalculator.calculateDeltas`
(`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPS/DeltaCalculator.kt`),
appliquée à la série brute `glucoseValues` (valides, `value > 39`, tri décroissant par
timestamp, point de référence = lecture la plus proche ≤ tick à 2,5 min près — si aucune
lecture dans `[tick − 2,5 min, tick]`, échec) :

- pour chaque lecture antérieure à `minutesAgo ∈ (0 ; 42,5]` :
  `avgDel = (bgRef − bgAntérieure) / minutesAgo × 5` ;
- `lastDeltas` : `minutesAgo ∈ [2,5 ; 7,5]` ; `shortDeltas` : `[2,5 ; 17,5]` ;
  `longDeltas` : `[17,5 ; 42,5]` ;
- `delta` = moyenne(`lastDeltas`), ou moyenne(`shortDeltas`) si `lastDeltas` est vide ;
  `shortAvgDelta` = moyenne(`shortDeltas`) ; `longAvgDelta` = moyenne(`longDeltas`) ;
  moyenne d'une liste vide = échec pour le delta concerné.
- Échec global (moins de 2 lectures exploitables, ou référence introuvable) ⇒ les trois
  deltas sont NULL. Échec partiel (ex. `longDeltas` vide) ⇒ seul le delta concerné est NULL.

Divergence assumée et nommée : le tick calcule ses deltas sur la série **bucketée/lissée**
(`InMemoryGlucoseValue.recalculated`), la reconstruction sur les valeurs stockées brutes.
`RECALC_DELTAS_V1` est donc une approximation fidèle en formule, pas une égalité bit à bit ;
c'est une des raisons d'être de `reconstructionVersion`.

### 3.5 TDD recalculée depuis les traitements — `TDD_TRAITEMENTS(début, fin)`

**Interdit :** utiliser `totalDailyDoses` comme source d'une feature TDD (cadre arrêté).
La table ne sert qu'au contrôle de divergence F5 (§4).

`TDD_TRAITEMENTS(a, b)` (en U, sur la fenêtre `[a, b)`) =

1. **Bolus :** somme des `boluses.amount` valides (`isValid = 1`, `referenceId IS NULL`)
   de `timestamp ∈ [a, b)`, types `NORMAL` et `SMB` ; type `PRIMING` **exclu** (l'amorçage
   de cartouche n'est pas une dose thérapeutique).
2. **Bolus étendus :** pour chaque `extendedBoluses` valide chevauchant `[a, b)` :
   `amount × chevauchement([timestamp, timestamp+duration), [a, b)) / duration`.
   Un extended bolus marqué `isEmulatingTempBasal = 1` est **exclu** d'ici (il est compté
   comme basale au point 3 via `temporaryBasals`, jamais deux fois).
3. **Basale délivrée :** intégration par pas de 5 minutes alignés sur l'epoch
   (`s = ⌊a / 300000⌋ × 300000`, pas de 300 000 ms jusqu'à `b`). Pour chaque pas
   `[s, s+5 min)` : débit = débit du `TemporaryBasal` actif en `s` s'il existe
   (`isAbsolute = 1` → `rate` en U/h ; sinon `rate` en % × basale de profil en `s`),
   sinon basale de profil en `s` (EPS actif en `s`, bloc `basalBlocks` à l'heure locale
   de `s`). Contribution = débit × (chevauchement du pas avec `[a, b)` en heures).
   C'est la même méthodologie par pas de 5 min que `TddCalculatorImpl.calculateInterval`
   (qui échantillonne profil/TBR/EB par pas de 5 min), restreinte aux tables brutes.
4. **Couverture :** si, sur la fenêtre, la proportion de pas de 5 min sans EPS actif
   dépasse **5 %**, le résultat est **indéfini** (NULL) : on ne fabrique pas de basale.
   Les quatre features TDD de la ligne passent alors à NULL ensemble, et le filtre F5
   pose son bit (§4). Sinon, somme des points 1–3.

Les fenêtres sont calculées **par jour calendaire et par fenêtre glissante de façon
incrémentale** par l'implémentation (balayage unique des traitements préchargés) ; la spec
impose le résultat, pas le plan d'exécution. Arrondi : aucun, `REAL` pleine précision.

### 3.6 Baseline bootstrap — `BASELINE_FORMULA_V1`

La baseline de référence du résidu, calculable depuis la seule ligne (cadre arrêté) :

```
si eventualBgMgdl IS NULL ou targetBgMgdl IS NULL
   ou variableSensMgdlPerU IS NULL ou variableSensMgdlPerU ≤ 0 :
       baselineSmbU = NULL                      (baseline indéfinie)
sinon :
       brut = (eventualBgMgdl − targetBgMgdl) / variableSensMgdlPerU    [U]
       baselineSmbU = max(0,0 ; brut)
```

Propriétés gravées : pas de plafond `maxSMB` dans la formule bootstrap (la borne historique
est inconnue, §2.4 — plafonner avec la préférence **courante** serait une fuite du présent
dans le passé) ; pas de plancher autre que 0 ; pas d'arrondi au pas de pompe (le résidu
`label − baseline` de SPEC 2 doit voir l'écart brut, pas un écart quantifié).

**Portée de la formule — décision de consolidation (revue du 19 nov. 2026, point 3).**
`BASELINE_FORMULA_V1` est un **proxy**, valable pour les seules lignes reconstruites
(`baselineFormulaVersion = 1`). Elle n'est **pas** la baseline de l'exécuteur : sans
plafond `maxSMB` ni intervalle, elle peut valoir plusieurs unités là où l'exécuteur
délivre une fraction de ce besoin. En conséquence :
- le natif (SPEC 5) **n'applique pas** cette formule : une ligne native porte dans
  `baselineSmbU` la baseline réelle de l'exécuteur SMB (post-L6, avant ajustement ML),
  avec `baselineFormulaVersion = 2` (`EXECUTOR_V1`) ;
- bootstrap et natif ne sont donc **pas** comparables ligne à ligne, et ne doivent pas
  l'être : un run d'entraînement est homogène en (`labelKind`, `baselineFormulaVersion`)
  (SPEC 2, étape 5) ;
- le corpus proxy sert au **criblage et à la vérification de bout en bout de la
  chaîne** ; il ne produit **aucun candidat promouvable** (choix (a) de la revue
  du 19 nov. 2026, point 1 : la cible « décidé − formule proxy » n'est pas celle
  du shadow natif « pré-caps − baseline exécuteur », et aucun démarrage à chaud
  n'est défini en V1 — le premier candidat promouvable vient d'un run 100 %
  natif) ; les portes de promotion et le véto hypo de la SPEC 4 ne s'évaluent
  que sur des lignes `EXECUTOR_V1`.

### 3.7 Mode dégradé `RECONSTRUCTED_TREATMENTS`

**Déclencheur (R2) :** sur la fenêtre d'import, les runs `AIMI` couvrent < 50 % des ticks
théoriques — typiquement `apsResults` absente, ou rognée à 2 jours par un VACUUM sous
pression (`trimForVacuum`, `VACUUM_TRIM_KEEP_DAYS = 2`) alors que `glucoseValues` et les
traitements couvrent des mois.

**Ticks synthétisés :** une ligne candidate par lecture `glucoseValues` valide de la
fenêtre (pas de rééchantillonnage : la grille du capteur **est** la grille des ticks).
Déduplication : deux lectures au même timestamp (capteurs multiples) → garder celle de
plus petit `id`, compter les autres (`duplicateGlucoseTimestampsDropped`).

**Colonnes reconstructibles** (sources du §3.3 adaptées) : `timestamp`, `utcOffset`
(de la lecture), `bgMgdl` (= `glucoseValues.value`), F02–F04 par `RECALC_DELTAS_V1`,
F07 `targetBgMgdl` par EPS + `TemporaryTarget` (§3.3 priorité 3), F10–F13 par
`TDD_TRAITEMENTS`, F14, F15, F16 (table `carbs`), F17–F20 par EPS actif, `outcomeBg30Mgdl`
+ `outcomeTimestampMs` (§3.8), `regimeFlags` bits 0–3, `contextCode` (règles §6.3, avec
COB traité comme inconnu : le contexte `MEAL_ANNOUNCED` repose alors uniquement sur la
table `carbs`), `createdAtMs`, `resolvedAtMs = createdAtMs`, `schemaVersion = 1`,
`reconstructionVersion = 1`, `baselineFormulaVersion = 1`, `phase = BASELINE`,
`decisionOrigin = UNKNOWN`, `labelKind = DECIDED`.

**Colonnes forcées à NULL :** `apsResultId`, `algorithm`, F05 `iobU`, F06 `cobG`,
F08 `variableSensMgdlPerU`, F09 `sensitivityRatio`, `eventualBgMgdl`, `baselineSmbU`,
`adjustmentCapU`, `maxIobU`, `maxSmbU`, `smbIntervalMin`, **`labelSmbU`** (les `boluses`
de type SMB relèvent du délivré ; la sémantique du label gravée au §5, DECIDED en
bootstrap et PRE_CAP en natif, interdit de les
substituer au label), `deliveredSmbU` (reste NULL : aucun rapprochement n'est fait à
l'import, dans aucun mode), prédictions et identités de modèles.

**Décision IOB/COB en mode dégradé : NULL, pas de recalcul approché.** Un recalcul IOB
fidèle exige le moteur `IobCobCalculator` (courbes DIA/ pic par traitement, profils
heure par heure) rejoué tick par tick hors boucle ; une approximation maison produirait
des features d'une autre distribution que les snapshots natifs et empoisonnerait toute
comparaison inter-modes. La V1 préfère des NULL honnêtes.

**Statut de ces lignes (gravé) :** `inResidualCorpus = 0` **toujours** (bit F11 interne
de comptabilité : `exclusionFlags` reçoit le bit réservé `0x800` « mode dégradé », hors
liste F1–F10, précisément pour que la cause soit lisible). Utilisables pour exactement
trois choses : (1) les **dénominateurs de couverture** et la statistique descriptive des
contextes (§6) ; (2) les distributions marginales de F01–F04 et F10–F20 (référence de
dérive pour SPEC 2, qui décide seule de l'usage) ; (3) la **validation croisée** des
formules `RECALC_DELTAS_V1` et `TDD_TRAITEMENTS` sur la période de chevauchement avec
`apsResults` quand elle existe. Inutilisables pour : tout entraînement supervisé, tout
calcul de résidu, toute porte d'activation (SPEC 4 ne compte que le corpus résiduel).

### 3.8 Résolution de l'outcome à +30 min (patron `SmbTrainingRowBuffer`)

Patron de code : `plugins/aps/.../ml/SmbTrainingRowBuffer.kt` — horizon nominal 30 min,
fenêtre d'acceptation **[+20 min, +45 min]** (`OUTCOME_HORIZON_MIN_MS`,
`OUTCOME_HORIZON_MAX_MS`), outcome manquant = champ vide, jamais une valeur périmée
(« a stale reading must never be written as if it were the outcome »).

Règle bootstrap (déterministe, rejouable) : parmi les lectures `glucoseValues` valides de
`[tick + 20 min, tick + 45 min]`, retenir celle qui minimise
`|timestamp − (tick + 30 min)|` ; à égalité, la plus ancienne. `outcomeBg30Mgdl` = sa
`value`, `outcomeTimestampMs` = son `timestamp`. Fenêtre vide ⇒ les deux colonnes NULL
et filtre F2. La même règle s'applique au mode dégradé et, par référence, à la résolution
native de SPEC 5.

### 3.9 Table de dégradation par champ manquant (mode BDD)

Tranché champ par champ : **Rejet** = pas de ligne ; **Exclusion** = ligne insérée,
`inResidualCorpus = 0` via le filtre indiqué ; **Dégradé** = ligne insérée, colonne NULL,
aucune exclusion par ce seul manque.

| Manque | Sort | Détail |
|---|---|---|
| `resultJson` absent ou illisible | **Rejet** | Compteur `rowsRejectedNoResultJson`. Label, baseline, BG primaire en dépendent. |
| `resultJson.$.bg` + `glucoseStatusJson.$.glucose` + GV proche tous absents | **Rejet** | Compteur `rowsRejectedNoBg`. |
| `resultJson.$.units` absent du JSON | **Dégradé + Exclusion** | `labelSmbU = NULL` (absent ≠ 0, §5) ; pas de label ⇒ pas de corpus. Compteur `rowsLabelAbsent`. |
| `resultJson.$.units` non fini ou hors [0 ; 15] | **Dégradé + Exclusion** | Filtre F9 (§4) : `labelSmbU = NULL`. 15 U = borne haute de `DoubleKey.OApsAIMIMaxSMB`. |
| `resultJson.$.eventualBG` ou `$.variable_sens` absents | **Dégradé + Exclusion** | `baselineSmbU = NULL` ⇒ résidu indéfini ⇒ pas de corpus. Compteur `rowsBaselineUndefined`. |
| `glucoseStatusJson` absent/illisible | **Dégradé conditionnel** | Deltas par `RECALC_DELTAS_V1` ; si le recalcul échoue : deltas NULL + Exclusion (F1). |
| `iobDataJson` absent | **Dégradé conditionnel** | Repli `resultJson.$.IOB` ; si absent aussi : `iobU = NULL` + Exclusion (feature cœur manquante). Compteur `rowsIobMissing`. |
| `mealDataJson` absent | **Dégradé conditionnel** | Repli `resultJson.$.COB` ; si absent aussi : `cobG = NULL` + Exclusion. Compteur `rowsCobMissing`. |
| `profileJson` absent | **Dégradé** | F17–F20 et F07 par EPS actif (§3.4) ; `maxIobU = NULL`, `smbIntervalMin = NULL` (F6 en repli chiffré). Aucune exclusion si l'EPS fournit F07/F17–F20. |
| `profileJson` absent **et** aucun EPS actif | **Dégradé + Exclusion** | F07/F17–F20 NULL ; baseline encore calculable si `resultJson` est complet, mais le contexte et le contrôle F5 sont aveugles : exclusion par F5 (couverture profil). |
| `autosensDataJson` absent | **Dégradé** | `sensitivityRatio` par `resultJson` seul ; NULL si absent des deux, sans exclusion (F09 est une feature, pas une entrée de baseline). |
| Fenêtre TDD sans couverture EPS ≥ 95 % | **Dégradé + Exclusion** | Quatre TDD NULL, filtre F5. |


---

## 4. (c) Filtres bootstrap — liste fermée F1–F10

Liste **fermée** : aucun autre motif d'exclusion ne peut être appliqué à l'import. Chaque
filtre pose son bit dans `exclusionFlags` (bit *i* − 1 pour F*i*, soit F1 = `0x001`,
F2 = `0x002`, …, F10 = `0x200`) et incrémente son compteur du rapport (§6.1). Les compteurs
ne sont **pas** exclusifs : une ligne peut porter plusieurs bits et compte dans chaque
filtre qui la frappe ; le rapport donne en plus le total « exclues, tous motifs » (union).

> Les filtres causaux AIMI existants (`SmbRefinementFeatureSchema.shouldUseForTraining` /
> `shouldUseCsvRowForTraining` : seuils sur `causalLearningQuality`,
> `causalProtectiveConfidence`, `decisionConflictFlags`, scores d'épuisement/fragilité)
> sont **vacants sur les lignes reconstruites** — ces colonnes n'existent dans aucun JSON
> d'`apsResults` — et ne sont donc **pas réutilisés** par la présente spec.

**F1 — Trou CGM autour du tick.** Exclusion si l'une des deux conditions est vraie :
(a) l'âge du BG source dépasse 10 min : `tick − timestamp de la lecture glucoseValues la
plus proche retenue pour F01 > 600 000 ms` (quand F01 vient des JSON, la lecture de
référence est la plus proche à ±2,5 min ; si aucune lecture n'existe à ±10 min du tick,
la condition est réputée vraie) ; (b) trou encadrant : deux lectures valides consécutives
encadrant le tick sont distantes de plus de 20 min. S'ajoute le cas du §3.9 : deltas NULL
après échec de `RECALC_DELTAS_V1` pose aussi le bit F1. *Compteur : `excludedF1CgmGap`.*

**F2 — Outcome inobservable.** Exclusion si la fenêtre `[tick + 20 min, tick + 45 min]`
ne contient aucune lecture `glucoseValues` valide (§3.8) : `outcomeBg30Mgdl IS NULL`.
La ligne est conservée (features et label restent valables pour les statistiques non
supervisées par l'outcome), seul le corpus résiduel la perd — SPEC 2 définit l'usage
exact de l'outcome ; SPEC 1 garantit qu'aucune ligne du corpus n'a un outcome fabriqué.
*Compteur : `excludedF2NoOutcome`.*

**F3 — Doublons de runs.** Pré-insertion (étape R5) : runs `AIMI` de même `timestamp` →
un seul traité (plus petit `id`). Les perdants ne sont pas des lignes et ne portent donc
pas de bit ; ils n'existent que par le compteur. *Compteur : `duplicateRunsDropped`.*

**F4 — Boucle ouverte ou pompe suspendue au tick.** Exclusion si au moins une condition
vraie au tick : (a) le `RunningMode` actif au tick
(`database/impl/.../entities/RunningMode.kt`, actif = dernier mode de
`timestamp ≤ tick` non expiré) vaut `OPEN_LOOP`, `DISABLED_LOOP`, `SUSPENDED_BY_PUMP`,
`SUSPENDED_BY_USER` ou `DISCONNECTED_PUMP` ; (b) un `TemporaryBasal` actif au tick a
`type ∈ {PUMP_SUSPEND, EMULATED_PUMP_SUSPEND}`. Principe : le filtre ne frappe que sur
**preuve positive** ; l'absence de ligne `runningModes` couvrant le tick ne prouve ni
l'ouverture ni la fermeture (hypothèse H4, §7) et ne frappe pas. *Compteur :
`excludedF4OpenLoopOrSuspended`.*

**F5 — TDD divergente ou incalculable.** Deux branches, un seul bit :
(a) **Divergence journalière :** pour chaque jour calendaire local J de la fenêtre où il
existe une ligne `totalDailyDoses` de source pompe (lignes dont
`interfaceIDs.pumpType ≠ CACHE` — les lignes CACHE sont des recalculs AAPS, les comparer
serait circulaire), comparer `TDD_TRAITEMENTS(J)` (jour complet, §3.5) à
`totalDailyDoses.totalAmount` du jour (si `totalAmount = 0`, prendre
`basalAmount + bolusAmount`) : divergence si
`|recalcul − stocké| / max(stocké ; 1,0) > 0,20`. **Toutes les lignes du jour J** sont
exclues (la TDD du jour contamine F10–F13 de chaque tick du jour et des fenêtres
glissantes voisines ; l'exclusion est journalière, pas par tick). Compteur en lignes et
en jours.
(b) **Incalculable :** couverture EPS < 95 % sur une fenêtre TDD (§3.5) ⇒ TDD NULL ⇒
exclusion de la ligne.
*Compteurs : `excludedF5TddDivergentRows`, `excludedF5TddDivergentDays`,
`excludedF5TddUncomputable`.*

**F6 — Ombre d'intervalle SMB.** Exclusion du corpus résiduel si le tick tombe dans
l'intervalle minimal suivant un SMB **délivré** : il existe un `boluses` valide de
`type = SMB` de timestamp `s` avec `tick − intervalle < s < tick` (bornes strictes :
`s = tick` est le SMB propre du tick et n'ombre pas son tick ; `s = tick − intervalle`
est hors ombre), où `intervalle = smbIntervalMin` de la ligne, ou **3 min** si
`smbIntervalMin IS NULL` (repli = défaut des préférences d'intervalle AIMI,
`IntKey.OApsAIMI*interval`, défaut 3). Raison : dans l'ombre, le label 0 du tick est une
conséquence mécanique de l'intervalle, pas une décision — l'y entraîner apprendrait au
modèle que « après un SMB, ne rien donner » est un choix de contexte. Les bolus `NORMAL`
(manuels ou calculateur) ne créent pas d'ombre. *Compteur : `excludedF6SmbShadow`.*

**F7 — Saturation des bornes : MARQUAGE, jamais exclusion.** Le bit n'existe pas dans
`exclusionFlags` ; F7 pose les bits 4 et 5 de `regimeFlags` (§2.3) et deux compteurs.
Problème borné honnêtement : `maxIobU` est connu par tick (§2.4), `maxSmbU` ne l'est pas.
- **Censure IOB suspectée** (bit 4) : `iobU ≥ maxIobU − 0,05` (marge résiduelle ≤ 0,05 U)
  **et** `labelSmbU = 0,0` **et** `baselineSmbU > 0,0`. Lecture : la baseline voulait
  donner, la tête IOB était pleine, rien n'est sorti — le 0 est probablement censuré.
- **Censure SMB suspectée** (bit 5) : `baselineSmbU > labelSmbU + adjustmentCapU`
  **et** `labelSmbU ≥ 1,0`. Lecture : le label atteint au moins le défaut historique des
  deux préférences de borne (1,0 U, `DoubleKey.OApsAIMIMaxSMB` et
  `OApsAIMIHighBGMaxSMB`) alors que la baseline demandait davantage au-delà de la marge
  ML : un plafonnement par une borne non persistée est plausible. C'est un **proxy
  conservateur**, pas un test : il sous-détecte (borne réelle > 1,0 U) et peut
  sur-détecter (autre garde ayant plafonné). SPEC 2 décide du traitement (pondération,
  perte censurée ou simple reporting) ; SPEC 1 garantit seulement que l'information
  n'est pas perdue et que **rien n'est exclu** sur ce soupçon.
*Compteurs : `markedF7IobSaturation`, `markedF7SmbSaturation`.*

**F8 — BG hors plage physiologique stockable.** Exclusion si `bgMgdl < 40` ou
`bgMgdl > 400`. (Le DAO glucose filtre déjà `value ≥ 39` ; la borne haute reflète le
plafond capteur usuel et l'échelle 40–400 du domaine.) *Compteur : `excludedF8BgRange`.*

**F9 — Label aberrant.** Si `labelSmbU` lu est non fini, < 0 ou > 15,0 : le label est
mis à NULL (jamais tronqué à la borne — un label « corrigé » serait une fabrication) et
la ligne est exclue. *Compteur : `excludedF9LabelAberrant`.*

**F10 — Échauffement capteur.** Exclusion si un `TherapyEvent` de type `SENSOR_STARTED`
ou `SENSOR_CHANGE` tombe dans `(tick − 30 min, tick]` : les lectures des 30 premières
minutes d'un capteur ne sont pas une vérité terrain. (Le bit régime 2 continue de
marquer la proximité ±30 min ; F10 ne frappe que la fenêtre d'échauffement amont.)
*Compteur : `excludedF10SensorWarmup`.*

### 4.11 Règle du corpus résiduel (figée)

```
inResidualCorpus = 1  ssi  TOUTES les conditions suivantes :
  - provenance = RECONSTRUCTED_BDD ou NATIVE        (jamais RECONSTRUCTED_TREATMENTS)
  - labelSmbU IS NOT NULL
  - baselineSmbU IS NOT NULL
  - outcomeBg30Mgdl IS NOT NULL
  - iobU IS NOT NULL et cobG IS NOT NULL et les trois deltas IS NOT NULL
  - exclusionFlags = 0                                (aucun de F1, F2, F4, F5, F6, F8, F9, F10)
inResidualCorpus = 0  sinon.
```

F3 agit avant insertion (pas de bit) ; F7 ne figure pas dans la règle (marquage seul).

---

## 5. (d) Zéros et label — sémantique DECIDED gravée

1. **Le label bootstrap est DECIDED, définitivement.** `labelSmbU = resultJson.$.units`
   de la **même ligne** `apsResults` : la dose que la boucle a décidée à ce tick. Aucun
   rapprochement temporel avec `boluses` n'est fait à l'import, dans aucun mode, et
   `deliveredSmbU` reste NULL sur toute ligne bootstrap. Changer cette sémantique
   exigerait une nouvelle `reconstructionVersion` et une ré-importation complète.
2. **Zéro ≠ absent.** Le patron est celui de `SmbTrainingRowBuffer.PendingRow.deliveredUnits`
   (« `null` means the dose of that tick is UNKNOWN… a tick that ran and chose to give
   nothing is stamped with `0.0` »), transposé au décidé :
   - `resultJson.$.units = 0,0` présent dans le JSON ⇒ `labelSmbU = 0,0` : décision
     explicite de ne rien donner. C'est la moitié du signal d'apprentissage.
   - champ `units` absent du JSON, ou `resultJson` sans décision ⇒ `labelSmbU = NULL` :
     label inconnu, ligne hors corpus.
   Le champ `RT.units` est nullable en Kotlin (`RT.kt`) ; l'absence sérialisée et le
   `null` JSON se traitent identiquement : NULL.
3. **Aucun équilibrage destructif à l'import.** L'import conserve **toutes** les lignes
   (zéros inclus, exclus incluses avec leurs bits), et se contente de compter :
   `labelZeroCount`, `labelNonZeroCount`, `labelAbsentCount` au rapport (§6.1). Tout
   équilibrage (sous-échantillonnage des zéros, pondération de classe, perte adaptée)
   appartient à l'entraînement, SPEC 2. Supprimer des zéros à l'import détruirait à la
   fois le dénominateur des contextes (§6) et la possibilité de ré-entraîner autrement.

---

## 6. (e) Fenêtre, volumes, couverture par contexte

### 6.1 Fenêtre par défaut — règle (pas un avis)

```
profondeur = (MAX(apsResults.timestamp) − MIN(apsResults.timestamp)) sur algorithm = AIMI,
             bornée par la fenêtre candidate de 186 j
windowEnd   = now − 45 min
windowStart = max(MIN(apsResults.timestamp AIMI), windowEnd − 90 j)
```

Soit : **fenêtre = min(profondeur AIMI réellement disponible, 90 jours)**, mesurée sur la
base réelle au moment de l'import — jamais supposée. Justifications du plafond 90 j
(contre 186 j) : (i) le volume cible du cadre (19 000–22 500 lignes) est déjà atteint à
90 j ; (ii) au-delà de 90 jours, la dérive patient/profil (changements de profil, de
capteur, de pompe, saisonnalité) dégrade le résidu plus que le volume ne l'améliore ;
(iii) la rétention routine d'`apsResults` est de 186 j (6 × 31 j) mais un `trimForVacuum`
peut l'avoir rognée à 2 j : seule la profondeur **mesurée** fait foi ; (iv) le
ré-import glissant (SPEC 2/5) rafraîchit la fenêtre, 90 j est une fenêtre de travail,
pas un horizon d'archive (l'archive est la purge à 400 j, §2.6).
Si la profondeur mesurée est < 30 j, l'import a quand même lieu ; le rapport porte
`insufficientDepth = true` et c'est SPEC 4 qui bloque l'activation — SPEC 1 ne bloque
pas la collecte.
Si `apsResults` est vide ou sous le seuil R2 : même règle appliquée à la profondeur
`glucoseValues` pour le mode dégradé.

**Rapport d'import (contenu figé, produit à chaque import)** — compteurs :
`mode` (BDD/TREATMENTS), `windowStart`, `windowEnd`, `runsRead`, `runsSkippedOtherAlgorithm`,
`duplicateRunsDropped`, `rowsInserted`, `rowsAlreadyPresent`, `rowsRejectedNoResultJson`,
`rowsRejectedNoBg`, `rowsLabelAbsent`, `rowsBaselineUndefined`, `rowsIobMissing`,
`rowsCobMissing`, `excludedF1CgmGap`, `excludedF2NoOutcome`, `excludedF4OpenLoopOrSuspended`,
`excludedF5TddDivergentRows`, `excludedF5TddDivergentDays`, `excludedF5TddUncomputable`,
`excludedF6SmbShadow`, `excludedF8BgRange`, `excludedF9LabelAberrant`,
`excludedF10SensorWarmup`, `markedF7IobSaturation`, `markedF7SmbSaturation`,
`excludedAnyFilter` (union), `residualCorpusRows`, `labelZeroCount`, `labelNonZeroCount`,
`labelAbsentCount`, `insufficientDepth`, + le tableau de couverture du §6.3.

### 6.2 Volumes attendus

| Cas | Lignes insérées | Corpus résiduel attendu | Commentaire |
|---|---|---|---|
| **Dominant** (90 j d'`apsResults` AIMI sains) | 19 000 – 22 500 (sur 25 920 théoriques ; l'écart = trous CGM, arrêts, redémarrages, runs non-AIMI) | ≈ 11 000 – 15 000 (55–70 % des insérées) | Pertes principales attendues : F6 (ombre SMB, le poste dominant dès que les SMB sont fréquents), F1+F2 (trous et outcomes, ~8–12 %), F4, F5, F10 (quelques %). Fourchette d'estimation, pas un engagement : le rapport réel fait foi. |
| **Dégradé** (`apsResults` absente/rognée) | ≈ nombre de lectures CGM de la fenêtre (jusqu'à ~25 920 à 90 j) | **0 par construction** (§3.7) | Lignes utiles aux dénominateurs et distributions, pas à l'entraînement supervisé. Le rapport l'affiche sans ambiguïté. |
| **Mixte temporel** (VACUUM récent : 2 j de runs + mois de traitements) | R2 choisit **un** mode par fenêtre d'import : si les runs couvrent < 50 %, toute la fenêtre est importée en mode dégradé ; un import ultérieur en mode BDD sur la sous-fenêtre couverte ajoutera les lignes `RECONSTRUCTED_BDD` (provenances distinctes, §2.5) sans toucher aux lignes dégradées. | selon sous-fenêtre | Aucune ligne n'est jamais « promue » d'un mode à l'autre en place. |

### 6.3 Couverture par contexte — définitions, métriques, seuils

**Classification (figée, première règle qui correspond gagne, dans cet ordre)** —
évaluée sur la ligne remplie, heure locale = `timestamp + utcOffset` :

| Ordre | Contexte | Règle exacte |
|---|---|---|
| C1 | `POST_HYPO` | Il existe une lecture `glucoseValues` valide < 70 mg/dL dans `[tick − 60 min, tick]` (le tick lui-même inclus). |
| C2 | `MEAL_ANNOUNCED` | Il existe une entrée `carbs` valide de `amount > 0` dans `[tick − 30 min, tick]`. (Le COB seul ne suffit pas : un COB résiduel sans annonce récente n'est pas un repas annoncé.) |
| C3 | `HYPER_CORRECTION` | `bgMgdl ≥ 180` **et** aucune entrée `carbs` dans `[tick − 120 min, tick]` **et** (`cobG` NULL ou `cobG ≤ 0,5`). |
| C4 | `UNANNOUNCED_RISE` | `shortAvgDeltaMgdl5m ≥ +3,0` **et** aucune entrée `carbs` dans `[tick − 120 min, tick]`. (Deltas NULL ⇒ règle inapplicable.) |
| C5 | `NIGHT` | Heure locale ∈ [0, 6). |
| C6 | `OTHER` | Aucune des règles ci-dessus. |

La priorité C1 > C2 > C3 > C4 > C5 tranche les chevauchements (un repas de nuit est un
repas ; une reprise post-hypo est d'abord un post-hypo). Le résultat est figé dans
`contextCode` à l'écriture.

**Métriques par contexte (figées)** — calculées sur la fenêtre d'import, lignes
`RECONSTRUCTED_BDD` et `NATIVE` uniquement (le mode dégradé ne fournit que le
dénominateur séparé `contextRowsTreatments`, jamais mélangé) :
`rows` (lignes du contexte), `corpusRows` (dont `inResidualCorpus = 1`),
`corpusLabelNonZero` (dont `labelSmbU > 0`), `corpusShare = corpusRows / rows`.

**Seuils de déclaration (figés, affichés tels quels à l'utilisateur à l'activation —
SPEC 4 rend, SPEC 1 chiffre) :**

| Contexte | COUVERT | PAUVRE | ABSENT |
|---|---|---|---|
| `MEAL_ANNOUNCED`, `HYPER_CORRECTION`, `UNANNOUNCED_RISE`, `NIGHT`, `OTHER` | `corpusRows ≥ 500` **et** `corpusLabelNonZero ≥ 100` | `corpusRows ≥ 100` **et** `corpusLabelNonZero ≥ 20`, sans atteindre COUVERT | sinon |
| `POST_HYPO` | `corpusRows ≥ 200` **et** `corpusLabelNonZero ≥ 40` | `corpusRows ≥ 50` **et** `corpusLabelNonZero ≥ 10`, sans atteindre COUVERT | sinon |

Le seuil POST_HYPO est abaissé parce que le contexte est structurellement rare et
critique en sécurité : exiger 500 lignes reviendrait à le déclarer absent chez presque
tout le monde, alors que 200 lignes corpus y portent déjà un signal exploitable par
SPEC 2. Un contexte ABSENT n'empêche pas l'import ; il est affiché et c'est SPEC 4 qui
décide des conséquences à l'activation.

---

## 7. Hypothèses non vérifiées dans l'arbre

- **H1 — Unicité des timestamps de runs.** Aucune contrainte d'unicité n'existe sur
  `apsResults.timestamp` (index simple seulement) ; l'existence de doublons est traitée
  par F3, mais leur fréquence réelle n'est pas mesurable depuis le code.
- **H2 — Stabilité du schéma `profileJson` sur 90 j.** `OapsProfileAimi` est le
  sérialiseur courant ; des runs écrits par des builds plus anciens de la fenêtre peuvent
  porter un JSON de profil sans certains champs (`max_iob`, `SMBInterval`, …). Le parseur
  de production est `ignoreUnknownKeys`, pas tolérant aux champs manquants non-nullables :
  la reconstruction doit donc parser en mode tolérant (champ absent = source absente,
  §3.9), ce que le code actuel de `fromDb` ne garantit pas pour `profileJson`.
- **H3 — Couverture de `preferenceChanges` pour les clés AIMI.** Non établie dans
  l'arbre (inventaire §4) ; la spec s'en passe entièrement (maxSMB bootstrap = NULL).
  Si une vérification ultérieure prouvait la couverture de `key_openapsaimi_max_smb`,
  récupérer `maxSmbU` exigerait une nouvelle `reconstructionVersion`.
- **H4 — Complétude de `runningModes`.** F4 ne frappe que sur preuve positive ; si
  l'historique des modes est lacunaire sur la fenêtre, des ticks en boucle ouverte
  peuvent passer le filtre. Aucun garde-fou de complétude n'existe dans l'arbre.
- **H5 — Nature des lignes `totalDailyDoses`.** La distinction pompe/CACHE par
  `interfaceIDs.pumpType` est le mécanisme du `TddCalculator` (lignes CACHE écrites par
  `InsertOrUpdateCachedTotalDailyDoseTransaction`) ; que toute ligne non-CACHE soit
  effectivement une vérité pompe synchronisée n'est pas démontrable depuis le code seul.
- **H6 — Horodatage des bolus SMB.** F6 suppose que `boluses.timestamp` (type SMB) est
  l'instant de délivrance à ±1 tick près ; un décalage de synchronisation pompe
  décalerait l'ombre d'autant. Non vérifiable dans l'arbre.
- **H7 — Taux de présence d'`eventualBG`/`variable_sens`/`units` dans l'historique.**
  Les trois champs sont nullables dans `RT.kt` ; leur taux de présence réel sur 90 j
  d'historique n'est connu qu'à l'import (compteurs `rowsBaselineUndefined`,
  `rowsLabelAbsent`). Les volumes du §6.2 supposent un taux élevé sans le garantir.
- **H8 — `SMBInterval` du `profileJson` vs intervalle effectif AIMI.** Le profil fige la
  préférence `ApsMaxSmbFrequency`, mais l'intervalle effectif du tick est calculé par
  `calculateSMBInterval()` dans `DetermineBasalAIMI2.kt` (contexte : repas, nuit, hypo,
  PKPD) et n'est persisté nulle part. F6 utilise donc l'intervalle de profil comme
  borne de référence : l'ombre réelle peut être plus longue, jamais plus courte que
  l'intervalle minimal de contexte — F6 est de ce fait un filtre **minimal** (il peut
  laisser passer des ticks encore en ombre effective longue).
- **H9 — Profondeur réelle d'`apsResults`.** La rétention de 186 j est la politique
  (`KeepAliveWorker`, 6 × 31 j), pas une garantie : `trimForVacuum` (2 j) et les
  nettoyages manuels la contredisent localement. La règle du §6.1 mesure, ne suppose pas.

## 8. Dépendances envers les autres specs (références, sans redéfinition)

- **SPEC 2 (entraînement Rust)** : définit le résidu à partir de `labelSmbU` et
  `baselineSmbU`, l'usage de `outcomeBg30Mgdl`, le traitement des lignes marquées F7,
  tout équilibrage (§5.3), et l'usage éventuel des distributions du mode dégradé (§3.7).
  SPEC 1 garantit : corpus extractible par `getResidualCorpus`, zéros conservés,
  compteurs complets.
- **SPEC 3 (format de modèle)** : définit le format d'`activeModelId` / `shadowModelId`
  et l'artefact de modèle. SPEC 1 garantit : colonnes de prédiction à NULL typé et
  invariant « prédiction ⇔ identité » (§2.2, col. 38–41).
- **SPEC 4 (portes d'activation)** : définit les seuils d'activation (volume minimal de
  corpus, fraîcheur, contextes exigés) et rend le rapport d'import (§6.1) et la
  couverture par contexte (§6.3) à l'utilisateur. SPEC 1 fournit les chiffres et les
  seuils de déclaration COUVERT/PAUVRE/ABSENT ; SPEC 4 décide des conséquences.
- **SPEC 5 (intégration temps réel)** : implémente l'écriture `NATIVE` au tick
  (features du tick, baseline **exécuteur `EXECUTOR_V1`** — jamais la formule
  proxy, qui ne sert qu'aux lignes reconstruites, §3.6 et harmonisation H-L —
  label `PRE_CAP` capturé avant les caps terminaux, `maxSmbU`
  effectif, bornes), la résolution à +30 min par la règle du §3.8 via
  `AimiMlSampleDao.resolveOutcome`, la pose des prédictions via `updatePredictions`,
  le câblage Room du §2.7, et la planification de la purge du §2.6. SPEC 1 garantit :
  schéma, DAO et sémantiques identiques pour le natif et le reconstruit.

---

*Fin de la SPEC 1. Toute modification d'une formule nommée (`BASELINE_FORMULA_V1`,
`RECALC_DELTAS_V1`, `TDD_TRAITEMENTS`), de la liste F1–F10, de la classification §6.3 ou
du schéma de features §1 exige une incrémentation de la version correspondante
(`baselineFormulaVersion`, `reconstructionVersion`, `schemaVersion`) et une révision de
cette spec.*


---

# SPEC 2 — Script d'entraînement du plugin ML AIMI : le pipeline du notebook porté en Rust

**Statut :** spécification normative, prête à remettre à un développeur. Aucune option ouverte : chaque point tranché ci-dessous est une définition. En cas de conflit entre cette spec et le code existant de la couche de raffinement, cette spec prévaut pour le plugin ; la couche de raffinement est absorbée, pas prolongée.
**Périmètre :** cette spec produit des **candidats** et leur journal. Elle ne promeut jamais. La promotion, hebdomadaire au plus, relève de la SPEC 4.
**Lecture effectuée (lecture seule, aucun fichier modifié) :** arbre extrait `~/scratch-aimi-tip` (branche `kmp-aimi-migration-study` @ tip `dff1b419`) et notebook `~/workspace/goals/aimi-kotlin-multiplatform-migration/files/ml-plugin/nightscout_ml_training_OpenApsAIMI_ISF.ipynb`.

**Sources de code citées dans cette spec :**
- `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/AimiSmbTrainingSchedule.kt` — schedule absorbé (constantes reprises §3).
- `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/AimiSmbTrainer.kt` — entraîneur absorbé (portes, clamp, circuit breaker, persistance d'état).
- `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/aimiNeuralNetwork.kt` (classe `AimiNeuralNetwork`) — forward maison, perte hybride, initialisation, normalisation.
- `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/TrainingConfig.kt` — défauts d'entraînement maison.
- `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/NeuralModelTrainer.kt` — split en blocs, statistiques de normalisation, portes de vivacité.
- `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/TrainingCircuitBreaker.kt` — disjoncteur partagé.
- `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/SmbRefinementFeatureSchema.kt` et `.../ml/AimiSmbCorpus.kt` — schéma de features et garde d'en-tête du corpus absorbé.
- `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/learning/BasalMlTrainingCoordinator.kt` — second précédent de coordination (rappelé quand il diverge).
- `plugins/aps/src/androidMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/learning/AimiMlTrainingScheduler.kt` et `.../learning/BasalMlTrainerWorker.kt` — patron WorkManager Android.
- `plugins/aps/src/iosMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/learning/IosMlTrainingScheduler.kt` — patron `BGProcessingTask` iOS.

---

## 0. Défauts du notebook : corrections normatives

Le notebook est la méthode de référence historique. Il n'est **jamais** copié. Chacun de ses défauts est nommé ici avec la correction que cette spec impose ; le développeur ne réintroduit aucun de ces comportements, même « pour aller vite ».

| # | Défaut du notebook (vérifié) | Correction imposée par la SPEC 2 |
|---|---|---|
| D1 | **Chirurgie du label** : cellule 2, `data.loc[(data['predictedSMB'] == 0) & (data['smbToGive'] > 0), 'predictedSMB'] = data['smbToGive']` — une colonne d'entrée est réécrite à partir de la cible. Contamination entrée/label. | **Interdite.** Aucune colonne du corpus n'est jamais réécrite par le pipeline. Le label du plugin est le **résidu** calculé à l'étape 5 (§1) : `y = label − baseline`, le label étant lu selon la règle d'homogénéité de l'étape 5 (`labelSmbU`, sémantique `labelKind` du run). Toute réécriture d'une feature à partir du label, du délivré ou de la baseline fait échouer le run en `ERREUR_INTERNE` (§4) avant l'étape 5. |
| D2 | **Équilibrage destructeur non seedé** : `build_tf_regression()` supprime `int(num_zero * 0.55)` lignes à zéro via `np.random.choice(...)` sans graine — ~55 % des zéros détruits, tirage non reproductible, lignes perdues pour tout usage ultérieur. | **Remplacé** par la méthode étagée de l'étape 7 (§1) : sous-échantillonnage seedé plafonné à 60 % de zéros dans le train + pondération de perte plafonnée. Aucune ligne n'est détruite dans le corpus ; la sélection est un masque recalculé à chaque run et journalisé. Graine nommée `seed_balance` (§1, étape 11). |
| D3 | **Splits aléatoires** : cellule 3, `train_test_split(..., test_size=0.2, random_state=42)` ; cellule 4, `df.sample(frac=0.8, random_state=0)`. Fuite temporelle : des ticks quasi identiques à 5 min d'intervalle tombent des deux côtés du split. | **Interdits.** Split uniquement en **blocs chronologiques** (étape 8, §1), avec zone de purge entre train, validation et held-out. Aucun tirage aléatoire ne décide de l'appartenance d'une ligne à un ensemble. |
| D4 | **Hyperparamètres déclarés ≠ effectifs** : cellule 4, `DEFAULT_HPARAMS = {'num_nodes_l1': 64, 'num_nodes_l2': 32}` fusionné par `{**DEFAULT_HPARAMS, **hparams}` écrase silencieusement les architectures non redéclarées ; la fonction retombe sur `epochs = hparams.get('num_epochs', 10)` alors que 40 epochs sont déclarés ; `learning_rate: 0.001` est déclaré mais jamais transmis (`optimizer='adam'` en chaîne, le taux est ignoré). | **Table unique et effective** (§1, étape 10) : les valeurs du tableau sont les valeurs exécutées, sans défaut caché, sans fusion. Le journal (§4) enregistre les hyperparamètres **effectivement lus par l'entraîneur**, relus depuis la structure de configuration au moment du run, pas depuis une constante d'affichage. Tout hyperparamètre absent du tableau n'existe pas. |
| D5 | **Aucune graine globale** : aucun `tf.random.set_seed` / `np.random.seed` global ; seul le split de la cellule 3 porte un `random_state=42` local. Deux exécutions du même notebook ne produisent pas le même modèle. | **Trois graines nommées et dérivées de façon déterministe** (étape 11, §1) : `seed_trainer`, `seed_split`, `seed_balance`. Même corpus + mêmes graines = même candidat (§2, déterminisme). |
| D6 | **Normalisation sérialisée dans le graphe sans journal** : `tf.keras.layers.Normalization` adaptée sur le train puis fondue dans le modèle exporté (`.h5` / `.tflite`) ; les moyennes/écarts-types ne sont écrits nulle part ailleurs. Impossible d'auditer avec quelles constantes un modèle servi a été entraîné. | Les statistiques sont calculées **sur le train seul** (étape 9, §1), sérialisées dans l'artefact modèle (SPEC 3) **et** recopiées intégralement dans le journal d'entraînement (§4). Un candidat dont les constantes de normalisation du journal diffèrent de celles de l'artefact est invalide. |

S'ajoutent deux pratiques du notebook, non listées comme défauts mais explicitement non reprises : le passage par un fichier Excel intermédiaire (`data.xlsx`) comme format de corpus — le plugin lit directement la table d'échantillons de la SPEC 1 — et l'évaluation sur un tirage aléatoire de 30 % (`df.sample(frac=0.3, random_state=0)` dans `compare_two_models`) — l'évaluation du plugin ne connaît que la validation chronologique de l'étape 8 et le held-out de promotion de la SPEC 4.

---

## 1. (a) Pipeline d'entraînement, étape par étape

Conventions : `N` désigne `ModelSpec.input_dim`, le nombre de features V1 défini par la SPEC 1 et porté par le format de la SPEC 3. Le pipeline ne connaît `N` que par le `ModelSpec` du modèle parent (ou, au bootstrap, par le schéma de la SPEC 1) ; il ne contient aucun littéral de dimension. Tous les compteurs nommés en `snake_case` dans cette section sont des champs obligatoires du journal (§4) ; un compteur absent du journal fait échouer la validation du journal, pas le run.

### Étape 1 — Chargement du corpus et fenêtre glissante

- **Entrées :** table d'échantillons de la SPEC 1 (schéma versionné, lu par son numéro de version) ; horodatage de fin de run `t_end` (millisecondes epoch, horloge murale du téléphone au déclenchement).
- **Règle de fenêtre :** sont chargées les lignes dont le timestamp de tick vérifie `t_end − 90 j ≤ ts ≤ t_end`, soit une fenêtre glissante de **90 jours** exactement (90 × 24 h, pas « 3 mois calendaires »). Tri strictement croissant par `ts` ; à `ts` égal, tri secondaire par identifiant de ligne de la SPEC 1, croissant. Cet ordre est l'ordre canonique de tout le pipeline.
- **Sorties :** tableau en mémoire `rows_window` (features `f32`, champs de la SPEC 1 : baseline et sa version, label `labelSmbU` et sa sémantique `labelKind`, provenance, marqueurs de phase, de régime et d'ombre).
- **Compteurs :** `rows_in_table` (lignes totales de la table), `rows_window` (lignes dans la fenêtre).

### Étape 2 — Segmentation par régime

- **Définitions :** un **événement de régime** est, au sens des marqueurs de la SPEC 1 : un changement de profil dont au moins un paramètre (ISF, ratio glucides, basal) varie de **±10 % ou plus** en valeur relative, un changement de pompe, ou un changement de capteur. *(Remplacé par D7-16 (SPEC 7) : la pompe et le capteur ne sont plus des événements de régime ; seuls un changement de profil permanent ≥ 10 % et un changement d'hôte ou de version de la formule de base coupent un régime.)* Le **régime courant** est le régime de la ligne la plus récente de la fenêtre.
- **Règle exacte (exclusion, pas de dépondération pondérée) :**
  1. Toute ligne dont l'identifiant de régime diffère du régime courant est **exclue** de l'entraînement et de la validation. Compteur : `rows_regime_excluded`.
  2. Toute ligne située dans les **6 heures** qui suivent un événement de régime (y compris dans le régime courant, juste après sa naissance) est **exclue** : c'est la zone de lavage (*washout*) où la baseline du tick mélange deux régimes. Compteur : `rows_regime_washout_excluded`.
  3. Il n'y a **aucune exception** à ces deux règles en V1 : en particulier, si le régime courant compte peu de lignes, on n'y réinjecte pas l'ancien régime ; le run échoue alors proprement en `DONNEES_INSUFFISANTES` (§4) plutôt que d'entraîner sur un mélange.
- **Sorties :** `rows_regime_kept`.
- **Compteurs :** `rows_regime_excluded`, `rows_regime_washout_excluded`, `rows_regime_kept`, `regime_id_current`, `regime_events_in_window`.

### Étape 3 — Segmentation par provenance

- **Règle exacte :** les lignes `NATIVE` sont toujours éligibles. Les lignes `RECONSTRUCTED_*` (filtres bootstrap déjà appliqués à l'import par la SPEC 1 ; le pipeline ne les ré-applique pas) sont éligibles sous plafond : après les étapes 2, 4, 5 et 6, si les lignes reconstruites représentent plus de **50 %** des lignes survivantes, les reconstruites **les plus anciennes** sont exclues jusqu'à repasser à 50 % exactement.
- **Validation et held-out d'entraînement (étape 8) — règle de repli bootstrap (revue du 19 nov. 2026, point 2).** La validation d'entraînement et le held-out d'entraînement sont composés de lignes `NATIVE` **par priorité**. Mais au bootstrap, il n'existe aucune ligne native : interdire les reconstruites y condamnerait chaque run bootstrap à `DONNEES_INSUFFISANTES`, alors que le bootstrap est le cas dominant. Règle : si les lignes natives étiquetées survivantes (après l'étape 5) sont **inférieures à 500**, les lignes `RECONSTRUCTED_BDD` sont admises dans la validation et le held-out d'entraînement, jusqu'à atteindre la taille cible de ces ensembles ; le journal consigne la composition exacte (`validation_native_lines`, `validation_reconstructed_lines`, `heldout_native_lines`, `heldout_reconstructed_lines`). Les lignes `RECONSTRUCTED_TREATMENTS` ne sont **jamais** admises (ni label ni baseline, SPEC 1). Dès que les natives atteignent 500 lignes étiquetées, la composition redevient 100 % native sans autre condition.
- **Distinction normative :** cette admission vaut pour la validation **d'entraînement** (sélection de modèle, early stopping, held-out produit par ce pipeline). Elle ne vaut **pas** pour les portes de promotion de la SPEC 4 : celles-ci, et le véto hypo, ne s'évaluent que sur des lignes natives à baseline exécuteur (`EXECUTOR_V1`, SPEC 1). Un candidat bootstrapé est donc produit normalement, puis promu uniquement sur évidence native accumulée en shadow (SPEC 4, §3).
- **Sorties :** `rows_provenance_kept`.
- **Compteurs :** `rows_native_kept`, `rows_reconstructed_kept`, `rows_reconstructed_capped_excluded`.

### Étape 4 — Nettoyage (règles fermées)

Chaque règle est binaire (garder / exclure), appliquée dans l'ordre écrit, et possède son compteur. Aucune valeur n'est jamais réparée, bornée ou imputée : une ligne douteuse sort, elle n'est pas corrigée.

1. **NaN / infini :** si une feature quelconque, la baseline ou le label est NaN ou ±Inf → exclusion. Compteur : `clean_nan_inf_excluded`.
2. **Feature hors domaine :** si une feature sort de l'intervalle `[min, max]` déclaré pour elle par la SPEC 1 → exclusion (pas de clamp). Compteur : `clean_out_of_domain_excluded`, plus un sous-compteur par feature `clean_out_of_domain__<feature_name>` pour la feature fautive (la première fautive dans l'ordre du schéma).
3. **Ligne incomplète :** si un champ obligatoire de la SPEC 1 est absent (feature manquante, timestamp absent, marqueurs absents) → exclusion. Compteur : `clean_incomplete_excluded`. Les champs optionnels de la SPEC 1 absents ne déclenchent pas cette règle ; leur traitement est celui de la SPEC 1.

- **Sorties :** `rows_clean`.
- **Compteurs :** les trois compteurs ci-dessus et `rows_clean`.

### Étape 5 — Construction des labels résiduels

- **Homogénéité du run (normatif — revue du 19 nov. 2026, points 1 et 3).** Un run déclare un couple (`labelKind`, `baselineFormulaVersion`) et son corpus ne contient que des lignes portant exactement ce couple ; toute ligne d'un autre couple est exclue avant cette étape, compteur `run_homogeneity_excluded`. En V1, deux couples existent : (`DECIDED`, `PROXY_FORMULA_V1` = 1) pour les lignes reconstruites du bootstrap, et (`PRE_CAP`, `EXECUTOR_V1` = 2) pour les lignes natives. On ne mélange jamais deux sémantiques de label, ni deux baselines, dans un même run : le résidu n'a de sens que contre une seule définition du label et une seule baseline.
- **Candidat bootstrap non promouvable (choix (a) — revue du 19 nov. 2026, point 1).** Un candidat entraîné sur le couple proxy apprend l'écart « décidé − formule », alors que le shadow le mesurerait sur l'écart « pré-caps − baseline exécuteur » : ce n'est pas la même cible, et aucun démarrage à chaud n'est défini en V1 (ce pipeline démarre toujours de poids He neufs). Un tel candidat est donc marqué `promotion_eligible = false` dans le journal et au registre (SPEC 4) ; il sert au criblage et à la vérification de bout en bout de la chaîne (capture → entraînement → shadow d'observation), jamais à la promotion. Le premier candidat promouvable est issu d'un run 100 % natif (≈ 2 000 lignes étiquetées, held-out de promotion de 7 jours exclu de son entraînement).
- **Label natif nettoyé de la propre sortie du modèle (revue du 19 nov. 2026, point 2).** Pour un run natif, le label effectif d'une ligne est `label_effectif = labelSmbU − a(t)`, où `a(t)` est l'ajustement du modèle actif effectivement appliqué à ce tick (`predictedActiveU` de la SPEC 1, 0 si NULL sur une ligne non ML). Sans ce retrait, le modèle s'entraînerait en partie sur sa propre sortie (boucle de renforcement) dès la phase ACTIVE. Une ligne d'origine ML (`decisionOrigin = ML`) dont `predictedActiveU` est NULL est exclue : compteur `label_ml_unadjustable_excluded`. Le label bootstrap (`DECIDED`) est utilisé tel quel : aucun modèle du plugin n'a contribué à ces décisions.
- **Formule exacte, sans variante :** pour chaque ligne survivante, `y = label_U − baseline_U`, en unités d'insuline du tick, calculée en `f64` à partir des deux valeurs `f32` du corpus. `label_U` est le champ `labelSmbU` de la SPEC 1, lu avec la sémantique `labelKind` du run ; `baseline_U` est `baselineSmbU`, dont la sémantique est la `baselineFormulaVersion` du run. Le modèle apprend `y` ; il n'apprend jamais `label_U`, jamais `baseline_U`, jamais un ratio. La colonne `deliveredSmbU` n'est **jamais** lue par ce pipeline : sur les lignes bootstrap elle est toujours NULL (SPEC 1), et l'utiliser comme label exclurait 100 % du corpus bootstrap.
- **Le cap d'exécution ne s'applique pas au label d'entraînement.** Le cap ±min(0,05 U ; 25 %) est une règle du chemin d'inférence (SPEC 5) ; les labels gardent leur valeur réelle, y compris au-delà du cap, pour que la tête apprenne la forme du résidu et pas une version déjà écrêtée.
- **Exclusions de cette étape, chacune comptée :**
  1. Baseline absente ou non finie → exclusion, compteur `label_missing_baseline_excluded`. (Une baseline NaN/Inf est déjà sortie à l'étape 4 si elle y est détectée comme champ numérique ; ce compteur couvre l'absence logique.)
  2. Label absent (`labelSmbU` NULL) → exclusion, compteur `label_missing_excluded`. (Ce compteur remplace `label_missing_delivered_excluded`, dont le nom supposait un label toujours DELIVERED et qui, appliqué au bootstrap DECIDED, excluait tout le corpus.)
  3. Ligne marquée **en ombre d'intervalle** par la SPEC 1 (marqueur d'ombre présent) → exclusion, compteur `label_shadow_excluded`. Ces lignes ne servent ni au train, ni à la validation, ni au held-out de ce run.
  4. **Aberration de label :** `|y| > 1,0 U` → exclusion, compteur `label_outlier_excluded`. Au-delà de 1,0 U d'écart entre label et baseline sur un tick, la ligne relève d'un événement hors modèle (bolus manuel, pré-bolus, erreur de journalisation), pas d'un résidu apprenable. Le seuil est fixe en V1. **Cas proxy :** dans un run (`DECIDED`, `PROXY_FORMULA_V1`), cette exclusion est attendue en masse — la formule proxy, sans plafond `maxSMB` ni intervalle, s'écarte fréquemment de plus de 1 U de la dose réelle en hyperglycémie ; elle y est comptée séparément (`label_proxy_outlier_excluded`) et ne signale pas des données fautives. C'est une des raisons pour lesquelles l'évidence proxy sert au criblage et à la vérification de la chaîne, jamais à la promotion (SPEC 4).
- **Sorties :** paires `(features, y)` horodatées, `rows_labelled`.
- **Compteurs :** les quatre compteurs ci-dessus, `rows_labelled`, `label_zero_share` (part des lignes avec `|y| < 0,005 U`, voir étape 7, mesurée avant équilibrage, en `f64`).

### Étape 6 — Garde de volume minimal

- **Règle :** si `rows_labelled < 2 000`, le run s'arrête : aucun candidat, journal produit, issue `DONNEES_INSUFFISANTES` (§4). Le seuil de 2 000 est le plancher du plugin ; il remplace, pour le plugin, le `MIN_TRAINING_SAMPLES = 10` de `AimiSmbTrainingSchedule.kt`, qui est un plancher de non-crash de la couche absorbée et non un plancher d'apprentissage. Le bootstrap (~19–22 k lignes, cadre arrêté) passe cette garde par construction ; elle protège les régimes jeunes (étape 2) et les fenêtres clairsemées.

### Étape 7 — Équilibrage des zéros (méthode tranchée : les deux étages)

- **Définition des classes :** classe **Z** (zéro) si `|y| < 0,005 U` (demi-pas de résolution du label : en dessous, label et baseline sont indiscernables) ; classe **NZ** sinon. Sur le corpus de référence de la couche absorbée, la part de zéros du label SMB est d'environ 78 % (mesure citée dans `NeuralModelTrainer.kt`, corpus du 2026-10-15) ; le résidu hérite de ce déséquilibre.
- **Étage 1 — sous-échantillonnage seedé des zéros, train uniquement.** Si, dans le futur ensemble d'entraînement (étape 8 appliquée avant équilibrage pour la détermination des ensembles, voir ordre ci-dessous), la part de Z dépasse **60 %**, on retire des lignes Z du train, tirées par le générateur de `seed_balance` (étape 11), jusqu'à atteindre exactement 60 % de Z ou épuisement du stock retirable. On ne retire **jamais** de ligne NZ. On ne retire jamais de ligne de la validation ni du held-out : l'équilibrage ne touche que le train. Compteurs : `balance_zeros_before`, `balance_zeros_dropped`, `balance_zeros_after`, `balance_zero_share_after`.
- **Étage 2 — pondération de perte par classe.** Chaque ligne du train reçoit un poids de perte : `w_Z = 1,0` ; `w_NZ = min(N_Z_conservés / N_NZ, 3,0)` calculé après l'étage 1, en `f64`. La perte du batch est la moyenne pondérée (somme des pertes pondérées divisée par la somme des poids du batch). Le plafond de 3,0 est fixe : au-delà, quelques résidus extrêmes domineraient le gradient. Compteur/journal : `balance_weight_nonzero` (valeur effective).
- **Ordre d'exécution contraignant :** split (étape 8) **avant** équilibrage. L'étage 1 a besoin de connaître le train pour ne toucher que lui ; les compteurs de l'étape 8 portent donc sur les ensembles avant équilibrage, et ceux de l'étape 7 sur le train après équilibrage. Aucune statistique d'équilibrage n'est calculée sur la validation.

### Étape 8 — Split en blocs chronologiques et held-out de promotion

- **Held-out de promotion :** les lignes dont `ts > t_end − 7 j` (les **7 derniers jours**, 168 h) forment le held-out. Elles sont **exclues de l'entraînement et de la validation de ce run**, intégralement, sans exception, y compris au bootstrap. Elles sont réservées à l'évaluation de promotion de la SPEC 4. Le pipeline les compte et les hache (elles entrent dans l'empreinte du corpus du journal) mais ne les lit jamais comme exemples. Compteur : `rows_heldout_promotion`.
- **Purge inter-ensembles :** le bloc de purge est de **12 lignes** consécutives (une heure à un tick par 5 min, reprise de `BLOCK_SIZE = 12` de `NeuralModelTrainer.kt`). Les 12 dernières lignes avant la frontière du held-out sont exclues de tout ensemble (compteur `rows_purge_excluded`) ; même règle à la frontière train/validation décrite ci-dessous quand elle tombe sur une limite de bloc — par construction des blocs, elle y tombe toujours, et la purge s'applique alors au dernier bloc du train adjacent à un bloc de validation uniquement pour la paire de blocs adjacents concernée par un changement de régime interne… **règle simplifiée et seule en vigueur :** la purge ne s'applique qu'à la frontière du held-out. Les blocs train/validation étant disjoints et entiers, aucune ligne n'est adjacente à cheval.
- **Blocs train/validation :** les lignes restantes (fenêtre moins held-out moins purge), dans l'ordre canonique, sont découpées en blocs consécutifs de **12 lignes**. Les blocs sont numérotés à partir de 0 dans l'ordre chronologique. Tout bloc dont `numéro mod 5 = 4` va en **validation** ; les autres vont en **train**. C'est la règle de `NeuralModelTrainer.splitInBlocks` de la couche absorbée, reprise telle quelle : la validation voit toutes les périodes (~20 % des lignes) sans jamais mélanger deux lignes voisines entre train et validation. Ratio résultant visé : **80 % train / 20 % validation**, à la granularité du bloc près.
- **Gardes :** si `train < 1 500` lignes ou `validation < 400` lignes après ce découpage, le run s'arrête en `DONNEES_INSUFFISANTES`. Si le découpage ne produit aucun bloc de validation (fenêtre trop courte), même issue — il n'y a **pas** de repli vers un split 80/20 séquentiel dans le plugin (le repli `split80_20` de `NeuralModelTrainer.kt` n'est pas repris : un split séquentiel pur mettrait toute la validation en fin de fenêtre, juste avant le held-out, et la rendrait non représentative).
- **Sorties :** `train_set`, `val_set`, `heldout_set` (empreinte seulement).
- **Compteurs :** `rows_train_pre_balance`, `rows_val`, `rows_heldout_promotion`, `rows_purge_excluded`, `blocks_total`, `blocks_val`.

### Étape 9 — Normalisation

- **Statistiques :** pour chaque feature `i` : moyenne arithmétique `mean_i` et écart-type **population** (division par `n`, comme `NeuralModelTrainer.inputNormalizationStats`) calculés sur le **train seul, après équilibrage** (les lignes retirées à l'étape 7 ne contribuent pas), en `f64`, en une passe de Welford à ordre fixe (ordre canonique des lignes). Aucune autre statistique (pas de médiane, pas de quantiles) en V1.
- **Garde par feature :** si `std_i` est non fini ou `≤ 1e-6`, alors `std_i := 1,0` ; si `mean_i` est non fini, alors `mean_i := 0,0`. C'est la garde de `AimiNeuralNetwork.setInputNormalization` et de `NeuralModelTrainer` (`MIN_INPUT_STD = 1e-6`), reprise à l'identique : une colonne constante reste non mise à l'échelle au lieu d'être amplifiée.
- **Application :** `x̂_i = (x_i − mean_i) / std_i`, appliquée à l'identique au train, à la validation et, plus tard, à l'inférence. La normalisation fait partie du modèle : les vecteurs `mean` et `std` sont sérialisés dans l'artefact (SPEC 3) et recopiés dans le journal (§4).
- **Compteurs/journal :** `norm_features_degenerate` (nombre de features ayant déclenché la garde), vecteurs complets `input_mean[]`, `input_std[]`.

### Étape 10 — Architecture et entraînement du candidat

**Architecture tranchée (tête d'écart, sortie scalaire) :**

```
Entrée (N) → Dense(16) + LeakyReLU(α=0,01) → Dense(8) + LeakyReLU(α=0,01) → Dense(1) linéaire → ŷ (résidu, en U)
```

- Justification d'architecture : le graphe UAM converti du notebook (18→9→5→2→1, couches 9/5/2 déclarées aux cellules 3 et 4) fournit l'entonnoir de référence ; la tête d'affinage éprouvée de la couche absorbée est le réseau à une couche cachée de `AimiNeuralNetwork` (défaut `hiddenSize = 8` dans `NeuralModelTrainer.trainAndPublish`), et la tête OREF maison utilise `HIDDEN = 16` (`OrefPersonalMlTrainer.kt`). La tête du plugin prend **deux couches cachées, 16 puis 8** : la première à la taille éprouvée OREF, la seconde à la taille éprouvée de l'affinage. Trois couches cachées façon UAM (9/5/2) sont écartées : sur ~20 k lignes et une sortie bornée en usage à ±0,05 U, la couche de 2 unités est un goulot qui favorise les modèles quasi constants que les portes de la couche absorbée ont déjà dû chasser.
- Pas de normalisation par couche (*layer norm* désactivée, comme le défaut `useBatchNorm = false` de `TrainingConfig.kt` : les entrées sont déjà z-scorées à l'étape 9).
- **Nombre de paramètres (poids + biais) :** `P(N) = (16·N + 16) + (8·16 + 8) + (1·8 + 1) = 16·N + 161`. Valeurs de référence : `N = 18` (dimension du graphe UAM) → **449 paramètres** ; `N = 21` (dimension `INPUT_SIZE` du schéma absorbé `SmbRefinementFeatureSchema.kt` : 10 base + 4 latentes + 3 mode + 3 causales + 1 tendance) → **497 paramètres**. La valeur V1 définitive est `16·N + 161` avec le `N` de la SPEC 1 ; les tailles cachées 16 et 8 ne dépendent pas de `N`.
- **Initialisation :** He uniforme, borne `±sqrt(2 / fan_in)` par couche (celle de `AimiNeuralNetwork`) ; biais initialisés à **0,01** (`INITIAL_BIAS` de `AimiNeuralNetwork`), sauf le biais de sortie, initialisé à la **moyenne des labels du train** avant la première époque (comportement de `AimiNeuralNetwork.trainWithValidation` sur réseau neuf : le biais de sortie porte la moyenne du label).

**Hyperparamètres effectifs — tableau unique (D4). Toute valeur exécutée est dans ce tableau ; toute valeur hors tableau est interdite.**

| Hyperparamètre | Valeur effective | Justification (une ligne) |
|---|---|---|
| Époques max | **300** | Valeur exécutée par la tête absorbée (`TrainingConfig(learningRate = 0.001, epochs = 300)` dans `AimiSmbTrainer.kt`) et par la tête T3C maison ; l'early stopping borne le coût réel. |
| Taille de batch | **32** | Défaut de `TrainingConfig.kt`, adapté à ~16 k lignes de train (~500 pas/époque) sans lisser le signal des résidus rares. |
| Optimiseur | **AdamW découplé** (β1 = 0,9 ; β2 = 0,999 ; ε = 1e-8) | L'unique chemin d'optimisation de `AimiNeuralNetwork` ; défauts de `TrainingConfig.kt`. |
| Taux d'apprentissage initial | **0,001** | Taux de la tête absorbée et de la tête T3C ; le taux déclaré du notebook (0,001) devient ici effectif (D4). |
| Décroissance du taux | **Cosinus de 0,001 à 0,0001** sur les époques effectivement courues, sans redémarrage | Évite les oscillations de fin d'entraînement d'un taux constant sur un label majoritairement nul, sans ajouter de phase d'entraînement. |
| Fonction de perte | **Hybride : 0,3 · MAE + 0,7 · MSE**, moyenne pondérée par les poids de classe de l'étape 7 | Perte de `AimiNeuralNetwork` (`MAE_WEIGHT = 0,3`, `MSE_WEIGHT = 0,7`) : la part MSE rend le résidu non nul coûteux, la part MAE borne l'influence des gros résidus. |
| Early stopping | **Patience 15 époques** sur la perte hybride de validation ; restauration des paramètres de la meilleure époque | Entre la patience 10 par défaut de `TrainingConfig.kt` (tête absorbée) et la patience 20 des têtes basale/T3C (`BasalMlTrainingCoordinator.kt`) ; restauration du meilleur instantané = comportement de `trainWithValidation`. |
| Régularisation | **Décroissance AdamW `weightDecay = 0,01`** appliquée aux poids seuls (jamais aux biais), une fois par batch ; pas de terme L2 ajouté à la perte ni à la validation | Défaut de `TrainingConfig.kt` et forme découplée de `AimiNeuralNetwork` ; la validation reste une mesure de fit pure, comme l'impose `NeuralModelTrainer`. |
| Dropout | **0,10** sur chacune des deux couches cachées, entraînement uniquement, dropout inversé | Défaut `useDropout = true, dropoutRate = 0,1` de `TrainingConfig.kt` ; taux faible parce que les couches sont petites (16 et 8 unités). |
| Écrêtage de gradient | **Norme globale écrêtée à 1,0** avant chaque pas AdamW | Seul ajout au précédent maison : garde anti-divergence nécessaire à la taxonomie d'échec `NAN_ENTRAINEMENT` (§4) sur un label à 60–78 % de zéros. |
| Graine d'entraînement | `seed_trainer` (étape 11) | Reproductibilité du run (D5). |

- **Déroulement :** pour chaque époque : mélange du train par `seed_trainer` (nouvelle permutation par époque, tirée du même flux), batches de 32 dans l'ordre de la permutation, forward/backward en `f64` (§2), un pas AdamW par batch. Après chaque époque : perte de validation (sans dropout, sans terme de régularisation). Arrêt selon l'early stopping ; les paramètres restaurés sont ceux de la meilleure époque de validation.
- **Contrôles en cours d'entraînement :** après chaque époque, si la perte de train ou de validation est NaN/Inf, ou si un poids devient non fini → abandon immédiat du run, issue `NAN_ENTRAINEMENT` (§4). Aucun candidat partiel n'est conservé.
- **Sorties :** candidat en mémoire (poids `f64`), métriques de l'étape 12.
- **Compteurs/journal :** `epochs_run`, `epochs_best`, `stopped_early` (booléen), `train_loss_best`, `val_loss_best`, `val_mae_U`, `val_rmse_U` (erreurs de validation en unités, sur les labels résiduels, sans pondération de classe).

### Étape 11 — Les trois graines

- **Noms (champs du journal et de la configuration du run) :** `seed_trainer` (initialisation des poids, permutations d'époques, masques de dropout), `seed_split` (réservée : le split de l'étape 8 est déterministe et n'en consomme pas en V1 ; la graine existe, est journalisée et vaut sa valeur dérivée, pour que tout futur tirage lié au découpage soit reproductible sans changer le format du journal), `seed_balance` (sous-échantillonnage de l'étape 7, étage 1, uniquement).
- **Source d'entropie initiale :** une **graine maîtresse patiente** `master_seed` (`u64`), générée **une seule fois** à l'activation du plugin depuis le générateur aléatoire du système d'exploitation (source CSPRNG de l'OS, jamais l'horloge, jamais un identifiant d'appareil), stockée dans le registre (SPEC 4) et jamais journalisée en clair : le journal n'en porte que l'empreinte `master_seed_fingerprint = SHA-256(master_seed)[0..8]`. Précédent maison pour une valeur fixe de repli en test : `DEFAULT_RANDOM_SEED = 20260822` de `TrainingConfig.kt`, qui est la graine maîtresse **des tests uniquement**, jamais celle d'un patient.
- **Dérivation déterministe (seule méthode en vigueur) :** pour un run d'empreinte de corpus `corpus_hash` (§4) et de modèle parent `parent_model_id` (chaîne vide au bootstrap) :
  `seed_X = u64_little_endian(SHA-256("aimi-ml-v1/" ‖ X ‖ "/" ‖ master_seed_be64 ‖ corpus_hash ‖ parent_model_id)[0..8])`, avec `X ∈ {trainer, split, balance}`.
  Conséquence normative : relancer le même run (même corpus, même parent, même patiente) redérive les mêmes trois graines et doit reproduire le même candidat (§2). Un run de rattrapage après échec n'est reproductible que s'il repart du même `corpus_hash` ; dès que le corpus change, c'est un nouveau run, avec de nouvelles graines dérivées.
- **Générateur consommant les graines :** **SplitMix64** (arithmétique entière `u64` uniquement, donc identique sur toutes les plateformes) ; les uniformes `f64` dans `[0, 1)` sont `(mot >> 11) · 2^-53` ; l'initialisation He consomme des uniformes ; les permutations utilisent Fisher-Yates piloté par le même flux. Aucun autre générateur n'est utilisé dans le pipeline.

### Étape 12 — Métriques du candidat et remise à la SPEC 4

- Le candidat est sérialisé au format de la SPEC 3 (poids convertis `f64 → f32` à la sérialisation, constantes de normalisation de l'étape 9 incluses, `parent_model_id` chaîné) et écrit dans l'espace **candidats** du registre (SPEC 4), jamais dans l'espace du modèle actif.
- Métriques jointes au candidat et au journal : `val_loss_best`, `val_mae_U`, `val_rmse_U`, `val_spread_heldout` (écart inter-déciles des prédictions sur la validation, définition de `NeuralModelTrainer.heldOutPredictionSpread`, fraction 0,10), `val_rmse_ratio_vs_mean` (RMSE du candidat sur la validation divisée par la RMSE du prédicteur constant « moyenne du train », définition `heldOutRmseAgainstMean`). Ces métriques sont **produites** par cette spec ; leurs seuils de promotion appartiennent à la SPEC 4 et ne sont pas redéfinis ici.
- Issue du run côté entraînement : `CANDIDAT_PRODUIT`. À partir de là, le destin du candidat (portes, ombre, promotion ou rejet) relève de la SPEC 4.

---

## 2. (b) Architecture logicielle Rust

### Crates (trois, ni plus ni moins en V1)

| Crate | Type | Contenu | Pourquoi |
|---|---|---|---|
| `aimi-ml-core` | `no_std` + `alloc`, bibliothèque | Arithmétique du réseau (forward en inférence et en entraînement unitaire), normalisation z-score, SplitMix64, fonctions mathématiques approuvées, **simulateur int8** (§5), types `ModelSpec` en mémoire. Aucune E/S, aucune horloge, aucun accès OS, aucun thread. | C'est le noyau partagé téléphone/Pebble : tout ce que la Pebble exécutera un jour (inférence + simulation int8) doit compiler en `no_std`. Tout ce qui exige `std` est donc interdit ici. |
| `aimi-ml-train` | `std`, bibliothèque | Le pipeline complet du §1 (étapes 1 à 12), AdamW, journal, hachage du corpus, distillation (§5, quand elle sera activée). Dépend de `aimi-ml-core`. | L'entraînement ne tournera jamais sur la Pebble ; il peut utiliser fichiers, horloge et allocation librement, sans contaminer le noyau. |
| `aimi-ml-ffi` | `cdylib` + `staticlib` | Frontière C ABI vers Kotlin (Android/iOS via Kotlin/Native et le shell commun). Dépend de `aimi-ml-train` et `aimi-ml-core`. Seule crate exposée au shell. | Isole tout l'`unsafe` et toute la gestion d'erreur de frontière en un seul endroit auditable. |

Règle de dépendance : `core ← train ← ffi`. Le shell Kotlin ne lie que `ffi`. Aucune crate ne dépend d'un framework d'apprentissage externe ; aucun code réseau dans les trois crates.

### Interface FFI — le shell Kotlin appelle, jamais l'inverse

Sur le chemin du tick comme sur le chemin d'entraînement, **tout appel est initié par le shell Kotlin**. Le Rust ne rappelle jamais le Kotlin : pas de callback, pas d'upcall, pas de thread Rust qui réveille le shell. L'avancement d'un entraînement long est obtenu par **scrutation** (`aimi_ml_train_status`), pas par notification.

Fonctions exportées (préfixe unique `aimi_ml_`, ABI C, symboles stables en V1) :

| Fonction | Signature conceptuelle | Rôle |
|---|---|---|
| `aimi_ml_abi_version()` | `() -> u32` | Version d'ABI (vaut 1 en V1). Le shell refuse de continuer si elle diffère de celle qu'il attend. |
| `aimi_ml_train_start(corpus_ptr, corpus_len, config_ptr, config_len, out_run_id: *mut u8[16]) -> i32` | Buffers plats en entrée (voir formats), identifiant de run en sortie. Retourne un code d'erreur (§ ci-dessous), jamais un pointeur de modèle. | Démarre un run d'entraînement **asynchrone** sur un thread de `aimi-ml-train` et rend la main immédiatement. Un second appel pendant qu'un run vit retourne `BUSY`. |
| `aimi_ml_train_status(run_id, out_status_ptr, out_status_len) -> i32` | Écrit un enregistrement de statut à taille fixe (état, étape courante, époques faites, code d'issue si terminé). | Scrutation par le worker d'orchestration (§3). |
| `aimi_ml_train_collect(run_id, out_model_ptr, out_model_len, out_journal_ptr, out_journal_len) -> i32` | Ne réussit que si le run est terminé ; copie modèle candidat et journal dans des tampons **alloués par l'appelant** après interrogation de taille (appel avec longueurs nulles = interrogation de taille). Libère le run. | Remise du candidat et du journal au shell, qui les persiste via le registre (SPEC 4). |
| `aimi_ml_train_cancel(run_id) -> i32` | Demande l'abandon propre du run (drapeau vérifié à chaque époque). | Utilisé à l'expiration du budget (§3) et à l'arrêt du plugin. Le run annulé produit quand même un journal (issue `AVORTE_BUDGET`). |
| `aimi_ml_predict_residual(model_ptr, model_len, features_ptr /* N × f32 */, out_residual: *mut f32) -> i32` | Inférence synchrone, allocation nulle après chargement du modèle par le shell en mémoire opaque. | Chemin du tick : le shell charge l'artefact actif (SPEC 3), garde ses octets, et appelle cette fonction par tick. Le Rust ne fait aucune E/S ici. |
| `aimi_ml_simulate_int8(teacher_ptr, teacher_len, student_ptr, student_len, ticks_ptr, ticks_len, out_metrics_ptr) -> i32` | Signée dès la V1, retourne `NOT_IMPLEMENTED` en V1 (§5). | Porte de synchro Pebble figée dès maintenant pour ne pas rouvrir l'ABI. |

**Formats d'échange.** Corpus : un seul tampon plat, en-tête fixe (version de schéma de la SPEC 1, `N`, nombre de lignes) suivi, par ligne et dans l'ordre du schéma de la SPEC 1 : timestamp `i64`, features `N × f32` en ordre ligne-major, baseline `f32`, label `f32`, `labelKind` `u8`, `baselineFormulaVersion` `u16` (avec drapeau de présence par champ optionnel porté par un masque `u32` par ligne), provenance `u8`, identifiant de régime `u32`, marqueurs `u32` (phase, ombre). Configuration du run : tampon plat versionné portant les trois graines dérivées par le shell ? **Non** — les graines sont dérivées **dans** `aimi-ml-train` à partir de `master_seed` transmise par le shell dans la configuration (la dérivation du §1 étape 11 est du code Rust testé, pas du code dupliqué en Kotlin) ; la configuration porte aussi `t_end`, `parent_model_id` et les constantes des étapes 2, 3, 5 et 8 sous forme de champs nommés, avec les valeurs de cette spec comme seules valeurs acceptées en V1 (toute autre valeur → `INVALID_ARGUMENT`). Modèle et journal : octets opaques pour le shell (format SPEC 3 pour le modèle, §4 pour le journal).

**Erreurs à la frontière.** Tout retour est un `i32` : `0 = OK`, `1 = INVALID_ARGUMENT`, `2 = BUSY`, `3 = INSUFFICIENT_DATA`, `4 = IO_ERROR`, `5 = NUMERIC_FAILURE`, `6 = BUDGET_EXCEEDED`, `7 = NOT_IMPLEMENTED`, `8 = INTERNAL`. Aucune exception, aucun `panic` ne traverse la frontière : chaque fonction exportée enveloppe son corps dans `catch_unwind`, convertit tout `panic` en `INTERNAL` et écrit un message court (≤ 256 octets UTF-8, sans donnée patiente) dans un tampon d'erreur thread-local lisible par `aimi_ml_last_error(buf, len) -> i32`. En compilation de production, `panic = "unwind"` est imposé à `aimi-ml-ffi` précisément pour que ce filet existe ; `aimi-ml-core` est écrit sans `panic` atteignable sur données d'entrée (indexation par tranches vérifiées, pas d'`unwrap` hors invariants internes prouvés).

### Déterminisme et arithmétique

- **Précisions, tranchées :** frontière et stockage des features en **`f32`** (format du corpus et de l'artefact) ; **tout le calcul d'entraînement en `f64`** (forward, backward, AdamW, statistiques de normalisation, labels résiduels) — c'est la précision de `AimiNeuralNetwork` (qui calcule en `Double`), et c'est elle qui rend l'early stopping et la comparaison au prédicteur constant stables sur un label à majorité de zéros ; inférence téléphone en **`f32`** après conversion des poids `f64 → f32` à la sérialisation, avec écart maximal toléré entre inférence `f64` de référence et inférence `f32` servi de **0,001 U** sur la validation du run (mesuré à l'étape 12, journalisé `inference_f32_max_abs_diff_U` ; au-delà, le candidat est produit mais marqué `f32_check_failed = true` pour la SPEC 4) ; simulation int8 en **entiers exacts** (§5).
- **Ordre des opérations figé :** accumulations toujours séquentielles dans l'ordre canonique des lignes, des features et des unités ; aucun parallélisme de réduction (pas de Rayon, pas de SIMD de réduction) dans l'entraînement ; un seul thread de calcul par run.
- **Pas de fast-math :** drapeaux interdits sur les trois crates : `-ffast-math`, `target-cpu=native`, toute option fusionnant multiplication-addition de façon non déterministe entre cibles. La contraction FMA est **désactivée** (`-C target-feature=-fma` sur les cibles qui l'activeraient par défaut) pour que téléphone et poste de test produisent les mêmes arrondis.
- **Fonctions mathématiques approuvées (liste fermée) :** dans `aimi-ml-core`, seules `sqrt` et `exp` de la crate `libm` (version épinglée dans `Cargo.lock`, journalisée dans le journal §4) sont autorisées ; `exp` ne sert qu'au calcul de tendance hérité et à la distillation, `sqrt` à l'initialisation, aux écarts-types et à AdamW. Toute autre fonction transcendante (`ln`, `powf`, `tanh`, `sin`…) est interdite en V1 et son introduction exige une révision de cette spec. LeakyReLU, MAE et MSE n'utilisent que `+ − × ÷` et comparaisons.
- **Contrat de reproductibilité :** même tampon corpus (donc même `corpus_hash`), même `master_seed`, même version des trois crates → même candidat, **à la tolérance du format près**, c'est-à-dire à l'arrondi `f64 → f32` de la sérialisation SPEC 3 près. Le test d'acceptation du développeur rejoue deux fois le run du corpus de bootstrap et compare les artefacts octet par octet après sérialisation.

---

## 3. (c) Orchestration sur le téléphone

### Déclencheurs exacts

Le schedule du plugin **est** celui de la couche absorbée, constantes reprises de `AimiSmbTrainingSchedule.kt`, sans retouche :

- `TRAIN_INTERVAL_MS = 6 h` — intervalle minimal entre deux **tentatives** (réussies ou non) ; en dessous, aucun run ne démarre, bootstrap compris.
- `MIN_NEW_ROWS_TO_RETRAIN = 200` — nombre minimal de lignes nouvelles (dans la table de la SPEC 1) depuis la dernière tentative comptabilisée pour déclencher.
- `STALE_ATTEMPT_MS = 24 h` — filet : si la dernière tentative date de plus de 24 h, un run démarre même sans les 200 lignes.
- Tolérance d'horloge reprise : un timestamp persistant situé plus de `CLOCK_SKEW_TOLERANCE_MS = 5 min` dans le futur est traité comme 0 (`sanitizeTimestamp`), pour qu'une horloge fausse ne gèle pas l'entraînement.

À ces trois règles s'ajoutent deux déclencheurs du plugin :

1. **Bootstrap :** aucun modèle actif **et** aucun candidat en attente → le premier run éligible démarre dès que l'intervalle de 6 h depuis l'activation est écoulé (ou immédiatement à l'activation si aucune tentative n'a jamais été comptabilisée), sans attendre les 200 lignes. La garde de volume de l'étape 6 reste en vigueur.
2. **Rattrapage hebdomadaire :** si aucune tentative n'a été comptabilisée depuis **7 jours**, le prochain créneau d'arrière-plan force une tentative quelles que soient les lignes nouvelles (les gardes des étapes 2 et 6 continuent de s'appliquer ; un corpus insuffisant produit un journal `DONNEES_INSUFFISANTES`, pas un entraînement forcé). Ce rattrapage est distinct de la promotion hebdomadaire de la SPEC 4 : il produit au plus un candidat, il ne promeut rien.
3. **Événement de régime :** le shell (qui observe les changements de profil ±10 %, de pompe et de capteur au sens de l'étape 2) notifie le planificateur du plugin par un appel interne `notifyRegimeChanged(atMs)` ; effet unique et exhaustif : remise à zéro du compteur de lignes de référence (`rowsAtLastTrain :=` nombre de lignes au moment de l'événement, de sorte que les « lignes nouvelles » se mesurent dans le nouveau régime) et pose d'un drapeau `regime_dirty = true` qui rend le prochain créneau éligible dès l'intervalle de 6 h écoulé, sans attendre 200 lignes ni 24 h. L'événement ne démarre **jamais** un entraînement synchrone. *(Remplacé par D7-16 (SPEC 7) : la pompe et le capteur ne sont plus des événements de régime ; seuls un changement de profil permanent ≥ 10 % et un changement d'hôte ou de version de la formule de base coupent un régime.)*

**Qui notifie quoi :** le compteur de lignes nouvelles est lu par le shell dans la table de la SPEC 1 (comptage seul, aucune ligne lue) à chaque réveil d'arrière-plan et à chaque événement de régime ; la décision de démarrer appartient à un objet unique du shell, `MlPluginTrainingScheduler`, qui applique les règles ci-dessus dans l'ordre : disjoncteur (§4) → intervalle 6 h → (bootstrap ∨ régime sale ∨ ≥ 200 lignes ∨ > 24 h ∨ rattrapage 7 j). Toute décision, positive ou négative, met à jour l'état « en attente » en mémoire (précédent : `currentWaitingStatusRef` de `AimiSmbTrainer.kt`) ; seule une tentative réelle met à jour l'état persistant.

### Contraintes d'exécution (patrons repris de l'arbre)

- **Android — WorkManager :** travail périodique unique `AIMI_ML_PLUGIN_TRAINER`, période **1 h**, politique `UPDATE`, **sans aucune contrainte** (ni charge, ni appareil inactif, ni réseau, ni batterie) — c'est le patron corrigé de `AimiMlTrainingScheduler.kt`, dont le commentaire établit que la combinaison charge + inactivité ne se produisait presque jamais et empêchait tout entraînement ; ne jamais réintroduire ces contraintes. Plus un travail ponctuel unique `AIMI_ML_PLUGIN_TRAINER_BOOTSTRAP`, politique `REPLACE` tant qu'aucun modèle actif n'existe, `KEEP` ensuite. Le worker (`CoroutineWorker` sur dispatcher d'E/S, précédent `BasalMlTrainerWorker.kt`) ne fait qu'évaluer le déclencheur et, le cas échéant, piloter `aimi_ml_train_start` / scrutation / `aimi_ml_train_collect`.
- **iOS — BGProcessingTask :** identifiant de tâche propre au plugin, enregistré avant la fin du lancement, requête avec `earliestBeginDate = +15 min`, `requiresExternalPower = false`, `requiresNetworkConnectivity = false`, reprogrammation **avant** l'exécution du travail (patron de `IosMlTrainingScheduler.kt` : si l'entraînement plante, le créneau suivant existe déjà). La cadence demandée est 1 h, comme Android ; iOS reste maître de l'horaire réel, et le filet de 24 h + le rattrapage de 7 j absorbent ce décalage.
- Dans les deux cas, l'entraînement est **découplé de l'usage** (précédent de `BasalMlTrainingCoordinator.kt`) : il tourne que la tête ML soit activée en dosage ou non, pour qu'un modèle soit prêt le jour où elle l'est.

### Budget maximal par run et abandon

- **Plafond : 10 minutes de temps mural et 240 secondes de temps CPU par run**, mesurés par le shell (mural) et par `aimi-ml-train` (CPU du thread de run). Le premier des deux plafonds atteint déclenche l'abandon. Plafond mémoire : **256 Mo** pour le processus de run (le corpus de 90 j en `f32` + les tenseurs `f64` d'un réseau de ~500 paramètres restent deux ordres de grandeur en dessous ; le plafond est un garde-fou, pas un dimensionnement).
- **Mécanisme tranché : abandon sec, sans checkpoint.** Le drapeau d'annulation est testé à chaque fin d'époque ; à l'abandon, les poids partiels sont **détruits**, aucun fichier de reprise n'est écrit, le journal est produit avec l'issue `AVORTE_BUDGET` (§4) et la tentative **est** comptabilisée pour l'intervalle de 6 h (sinon un téléphone lent bouclerait sur des runs trop longs à chaque créneau). Justification : le modèle compte ~500 paramètres et le corpus ~20 k lignes ; reprendre à zéro au créneau suivant coûte moins cher, en code et en risque, qu'un format de checkpoint à versionner, tester et chaîner aux graines.
- Un run qui dépasse le budget **trois créneaux de suite** sur le même `corpus_hash` cesse d'être reprogrammé par le filet de 24 h jusqu'à l'arrivée de 200 lignes nouvelles : c'est une règle du planificateur, journalisée comme `budget_starved = true` dans le troisième journal.

### Concurrence

- **L'entraînement ne tourne jamais sur le chemin du tick.** Il vit uniquement dans le worker d'arrière-plan (Android) / la tâche d'arrière-plan (iOS) et, côté Rust, sur le thread de run de `aimi-ml-train`. Le chemin du tick n'appelle que `aimi_ml_predict_residual`, synchrone et sans allocation après chargement.
- **Un seul run à la fois** : verrou d'exclusion mutuelle côté shell (précédent : `trainMutex` de `AimiSmbTrainer.kt` et de `BasalMlTrainingCoordinator.kt`) doublé du code `BUSY` côté FFI. Un déclenchement pendant un run est ignoré, pas mis en file.
- **Inférence pendant un entraînement :** elle utilise le **modèle actif précédent**, chargé en mémoire par le shell, dont les octets sont immuables pendant toute sa vie d'actif. L'entraînement écrit un candidat disjoint ; rien, dans un run, ne modifie, ne recharge ni n'invalide le modèle actif. Le remplacement de l'actif relève exclusivement de la SPEC 4.

---

## 4. (d) Échecs, journal d'entraînement, registre

### Taxonomie fermée des issues de run

Toute fin de run a exactement une issue de cette liste. Aucune autre valeur n'est permise dans le journal ni dans le registre.

| Issue | Définition | Nouvelle tentative | Alimente le disjoncteur |
|---|---|---|---|
| `CANDIDAT_PRODUIT` | Un candidat sérialisé et son journal ont été remis au registre (SPEC 4). Ce n'est pas un échec. | Selon le schedule (§3). | Non — **réinitialise** le compteur du disjoncteur. |
| `REJETE_PAR_LES_PORTES` | Le candidat a été produit, puis refusé par les portes de la SPEC 4. **Ce n'est pas un échec d'entraînement** et il n'est pas décidé par cette spec ; il est seulement distingué ici pour interdire toute confusion : le journal d'entraînement du run dit `CANDIDAT_PRODUIT`, le verdict `REJETE_PAR_LES_PORTES` vit dans le registre (SPEC 4). | Selon le schedule. | **Non, jamais.** Précédent repris de `AimiSmbTrainer.kt` (règle R-CB) : un candidat refusé ne doit pas désactiver le modèle en service. |
| `DONNEES_INSUFFISANTES` | Garde de l'étape 6, gardes de l'étape 8, ou fenêtre vide de lignes étiquetables. Échec **avorté avant entraînement**. | Pas avant 200 lignes nouvelles ou le filet de 24 h. | Non. |
| `CORPUS_ILLISIBLE` | Schéma de la table incompatible, en-tête/colonnes non conformes à la SPEC 1, tampon corpus incohérent à la FFI. Précédent : `REFUSED_HEADER` de `AimiSmbTrainer.kt`. Échec **avorté avant entraînement**. | Pas avant changement de `corpus_hash`. | Non. |
| `NON_CONVERGENCE` | Entraînement terminé sans divergence numérique, mais perte de validation finale non finie au sens large (jamais inférieure à la perte du prédicteur constant « moyenne » dès la première époque mesurable) **ou** aucune époque n'a amélioré la validation. Le run ne produit pas de candidat. Échec **avorté après entraînement**. | Au prochain créneau éligible du schedule. | Oui, sauf si un modèle actif est en service (même règle R-CB que pour les portes : on ne compte l'échec que si rien n'est en service). |
| `NAN_ENTRAINEMENT` | NaN/Inf détecté dans une perte, un gradient ou un poids pendant l'entraînement (contrôles de l'étape 10). Échec **avorté pendant l'entraînement**, candidat partiel détruit. | Au prochain créneau éligible. | Oui, avec la même exception R-CB. |
| `BUDGET_DEPASSE` | Plafond mural ou CPU du §3 atteint, ou annulation par le shell. Issue journalisée `AVORTE_BUDGET`. | Au prochain créneau éligible ; voir la règle d'affamement du §3. | Non. |
| `ERREUR_FFI` | Code d'erreur FFI inattendu, `catch_unwind` déclenché côté Rust, ou statut de run introuvable. | Au prochain créneau éligible. | Oui, sans exception (la frontière elle-même est suspecte). |
| `ERREUR_IO` | Lecture de la table ou écriture du candidat/journal impossible côté shell ou côté Rust (`IO_ERROR`). | Une relance au créneau suivant ; pas de relance immédiate dans le même créneau. | Oui, à partir du **deuxième** échec `ERREUR_IO` consécutif (le premier est présumé transitoire : stockage momentanément indisponible). |
| `ERREUR_INTERNE` | Tout le reste, y compris la violation D1 détectée (réécriture de colonne) et tout invariant du pipeline violé. | Au prochain créneau éligible. | Oui, sans exception. |

**Disjoncteur (constantes reprises de l'existant) :** après **3 échecs consécutifs alimentant le disjoncteur**, pause de **6 heures** pendant laquelle aucun run ne démarre (état « en attente », jamais écrasant la dernière issue réelle — précédent de `AimiSmbTrainer.kt`). Ce sont les constantes `DEFAULT_MAX_FAILURES = 3` et `DEFAULT_COOLDOWN_MS = 6 h` de `TrainingCircuitBreaker.kt`. Tout run `CANDIDAT_PRODUIT` remet le compteur à zéro. Les compteurs du disjoncteur (échecs consécutifs, fin de pause) sont persistés par le shell dans l'état d'entraînement du plugin, à côté des compteurs du schedule (`lastAttemptMs`, `lastTrainMs`, `rowsAtLastTrain` — précédent : fichier d'état JSON écrit par remplacement atomique, `smb_ml_training_state.json` côté absorbé).

**Tentative comptabilisée :** `lastAttemptMs` est mis à jour dès qu'un run **démarre réellement** (après les gardes de déclenchement), quelle que soit son issue — précédent de `AimiSmbTrainer.kt`, où l'intervalle et le filet se mesurent à la tentative et non au succès, pour qu'une série de refus ne gèle pas l'horloge. `lastTrainMs` (dernier `CANDIDAT_PRODUIT`) n'est mis à jour que sur `CANDIDAT_PRODUIT`.

### Journal d'entraînement — produit dans tous les cas

**Format :** un objet **JSON** par run, sérialisation canonique (clés triées, nombres en notation fixe), nommé `train-<run_id>.json`, rangé par le shell sous le répertoire du plugin : `ml-plugin/training-journal/` (relatif au répertoire de données AIMI porté par la couche de stockage existante). Un index append-only `training-journal/index.jsonl` reçoit une ligne par run (run_id, timestamp, issue, empreinte du candidat ou `null`). **Le journal est produit pour toute issue, y compris `DONNEES_INSUFFISANTES`, `CORPUS_ILLISIBLE` et `AVORTE_BUDGET`** ; pour les issues antérieures à l'étape 5, les champs non encore calculés valent `null`, jamais absents. Rétention : les 52 derniers journaux (un an de promotions hebdomadaires potentielles) ; au-delà, suppression des plus anciens par le travail de rétention existant.

**Les 10 points acquis, champs obligatoires du journal :**

1. **Corpus :** `corpus_hash` = SHA-256 du tampon corpus canonique transmis à la FFI ; `window_start_ms`, `window_end_ms` ; `rows_in_table`, `rows_window` ; version du schéma de la table (SPEC 1).
2. **Schéma :** `schema_version` de la SPEC 1, `input_dim N`, liste ordonnée des noms de features telle que lue dans le `ModelSpec`/schéma.
3. **Label et définition :** `label_definition` **suit le couple du run** : `"residual_decided_proxy_minus_baseline_U"` pour un run (`DECIDED`, `PROXY_FORMULA_V1`), `"residual_pre_cap_executor_minus_baseline_U"` pour un run (`PRE_CAP`, `EXECUTOR_V1`) — le journal consigne aussi `label_kind` et `baseline_formula_version` du run, et `own_output_subtracted = true` pour les runs natifs (retrait de `a(t)`, étape 5). `label_outlier_threshold_U = 1.0`, cap d'exécution rappelé (`cap_U = 0.05`, `cap_fraction = 0.25`) à titre de contexte, avec `cap_applied_to_labels = false`.
4. **Nettoyage et compteurs :** tous les compteurs des étapes 1 à 8, nommés exactement comme dans le §1 (régime, provenance, nettoyage, label, split, équilibrage), sans agrégation.
5. **Graines :** `seed_trainer`, `seed_split`, `seed_balance` (valeurs dérivées, en décimal), `master_seed_fingerprint`, version de l'algorithme de dérivation (`"sha256-splitmix64-v1"`).
6. **Hyperparamètres effectifs :** l'intégralité du tableau de l'étape 10, relue depuis la configuration exécutée, plus l'architecture (`layers = [N, 16, 8, 1]`, `param_count`).
7. **Constantes de normalisation :** vecteurs complets `input_mean[]` et `input_std[]` en `f64`, `norm_features_degenerate`.
8. **Métriques produites :** celles de l'étape 12 (`val_loss_best`, `val_mae_U`, `val_rmse_U`, `val_spread_heldout`, `val_rmse_ratio_vs_mean`, `inference_f32_max_abs_diff_U`), `epochs_run`, `epochs_best`, `stopped_early`, durées (`wall_ms`, `cpu_ms`) et issue du run.
9. **Modèle parent et provenance chaînée :** `parent_model_id` (ou `null` au bootstrap), `candidate_model_id` (ou `null` si avorté), `parent_corpus_hash` du run qui a produit le parent, quand il est connu.
10. **Environnement et versions :** versions des trois crates (`aimi-ml-core`, `aimi-ml-train`, `aimi-ml-ffi`), version d'ABI FFI, version épinglée de `libm`, plateforme (`android` / `ios`), version de cette spec (`"SPEC2-v1"`).

### État du registre après chaque type d'issue

- **Invariant absolu : le modèle actif n'est jamais touché par un échec d'entraînement**, ni par un candidat produit. Aucune issue du tableau ci-dessus n'écrit dans l'espace actif du registre (SPEC 4) ; les seules écritures permises à cette spec sont : l'espace candidats (sur `CANDIDAT_PRODUIT`), le journal, l'index, et les compteurs d'état d'entraînement du shell.
- `CANDIDAT_PRODUIT` : candidat + métriques écrits dans l'espace candidats ; `lastTrainMs` et `rowsAtLastTrain` mis à jour ; disjoncteur remis à zéro.
- `REJETE_PAR_LES_PORTES` : écrit par la SPEC 4 dans le registre, pas par cette spec ; côté entraînement, rien ne change (le run reste `CANDIDAT_PRODUIT` dans son journal).
- Échecs avortés (`DONNEES_INSUFFISANTES`, `CORPUS_ILLISIBLE`, `NON_CONVERGENCE`, `NAN_ENTRAINEMENT`, `BUDGET_DEPASSE`, `ERREUR_FFI`, `ERREUR_IO`, `ERREUR_INTERNE`) : aucun candidat écrit ; `lastAttemptMs` mis à jour (la tentative a réellement démarré, sauf `DONNEES_INSUFFISANTES` et `CORPUS_ILLISIBLE` détectés **avant** démarrage effectif de l'entraînement — dans ces deux cas `lastAttemptMs` est quand même mis à jour, car le précédent absorbé comptabilise toute tentative passée les gardes de déclenchement, et ne pas le faire relancerait le même refus à chaque créneau horaire) ; compteur du disjoncteur incrémenté ou non selon la colonne du tableau ; dernière issue réelle persistée pour l'affichage (précédent : `TrainingResult` de `AimiSmbTrainingResult.kt`, champs `atMs / outcome / totalRows / samplesAfterFilter / rowsRejectedByFilter / gateDetail` — le plugin reprend cette forme en y ajoutant `run_id` et `corpus_hash`).

---

## 5. (e) Distillation de l'étudiant int8 — décision et gel V1

**Décision tranchée : la distillation est un lot ultérieur (lot Pebble), pas une étape du pipeline V1.** En V1, aucun étudiant n'est entraîné, aucun artefact int8 n'est produit, et la fonction FFI `aimi_ml_simulate_int8` retourne `NOT_IMPLEMENTED`. Justification : la V1 sert le téléphone seul ; entraîner un étudiant sans cible de synchro reviendrait à maintenir un second modèle sans consommateur, et le budget d'erreur ci-dessous ne peut être validé utilement que contre la chaîne Pebble réelle.

**Ce que la V1 fige dès maintenant, pour ne jamais rouvrir le format (SPEC 3) ni l'ABI :**

1. **Champs du format réservés dans le `ModelSpec` (SPEC 3) :** `watch_feature_mask` (masque de bits de longueur `N`, le sous-ensemble montre), `teacher_model_id` (chaînage vers l'enseignant), `distill_error_budget_p99_U = 0.005`, `distill_error_budget_max_U = 0.025`, `student_artifact_ref` (vide en V1). Un `ModelSpec` V1 sans ces champs est invalide ; un `ModelSpec` V1 avec `student_artifact_ref` non vide est invalide.
2. **Sous-ensemble montre :** déclaré **dans le `ModelSpec` de chaque modèle enseignant** (jamais codé en dur côté montre) via `watch_feature_mask`. La règle de déclaration V1 : le masque ne peut contenir que des features calculables sur la montre seule (features du tick courant, sans historique téléphonique ni donnée physiologique externe) ; la validation de cette règle appartient à la SPEC 3, le masque lui-même est produit par le shell au moment de la création du `ModelSpec`.
3. **Entrées de la distillation (figées) :** le modèle enseignant (candidat promu, jamais un candidat non promu), le masque montre ci-dessus, et le jeu de ticks de rejeu constitué des lignes `NATIVE` du train + validation du run de l'enseignant (jamais le held-out de promotion).
4. **Méthode (figée) :** l'étudiant est un réseau de même famille que la tête (couches denses + LeakyReLU), entraîné **sur les sorties de l'enseignant restreintes au masque montre** (cibles = prédictions `f32` de l'enseignant sur les ticks de rejeu, pas les labels résiduels), puis quantifié int8 par canal avec échelles calibrées sur les **distributions réelles** des activations mesurées sur ces mêmes ticks (percentile 99,9 par canal, pas de calibration sur données synthétiques).
5. **Budget d'erreur comme porte de synchro (figé) :** avant toute synchro BLE, l'écart étudiant int8 vs enseignant `f32`, mesuré **avant clamp** sur le rejeu des ticks réels du point 3, doit vérifier **p99 ≤ 0,005 U** et **max ≤ 0,025 U**. En dehors du budget : pas de synchro, l'étudiant est rejeté (ce rejet n'est pas un échec d'entraînement au sens du §4 ; il est journalisé dans le journal de distillation du lot Pebble).
6. **Artefact (figé) :** l'artefact étudiant est un artefact SPEC 3 distinct de l'enseignant, portant `teacher_model_id`, le masque, les échelles int8 et les deux métriques d'erreur mesurées.
7. **Simulateur int8 côté téléphone (figé) :** la validation du budget se fait avec le **simulateur int8 de `aimi-ml-core`** — arithmétique entière exacte, bit-à-bit identique à l'exécution Pebble visée — exécuté sur le téléphone contre l'artefact exact (les octets mêmes qui seraient synchronisés), jamais contre une reconstruction. C'est ce simulate V1, déjà livré et testé en V1 bien qu'inutilisé en production, qui rend la porte du point 5 opposable plus tard sans rouvrir le format.

---

## Hypothèses non vérifiées dans l'arbre

- **H1 — La SPEC 1 n'a pas été trouvée** dans l'arbre extrait ni dans `~/workspace/goals/aimi-kotlin-multiplatform-migration/files/ml-plugin/` (qui ne contient que l'inventaire BDD et le notebook). Le nombre de features V1 `N`, les noms exacts des champs baseline/délivré, l'encodage des marqueurs de régime, de phase et d'ombre, et les intervalles de domaine par feature sont donc référencés, pas vérifiés. L'architecture (§1 étape 10) est définie en fonction de `N` précisément pour survivre à cette inconnue ; les valeurs 449/497 paramètres sont des instantiations sur les dimensions vérifiées (18 UAM d'après le cadre fourni, 21 du schéma absorbé), pas la valeur V1.
- **H2 — Le graphe « UAM converti 18→9→5→2→1 »** est pris du cadre arrêté de la tâche. Dans le notebook lu, les architectures vérifiables sont 9→5→2 (cellules 3 et 4, entrées de 10 colonnes pour la tête ISF de la cellule 3 et vecteur de test de 38 valeurs à la cellule 4) ; aucune conversion 18 entrées n'a été retrouvée dans l'arbre. La spec n'en dépend que comme point de départ d'architecture.
- **H3 — Aucun code Rust n'existe dans l'arbre** (recherche sans résultat sur les crates et l'ABI) : la découpe en crates du §2 est une création de cette spec, sans précédent local à citer.
- **H4 — La suppression de ~55 % des zéros du notebook** est vérifiée dans `build_tf_regression()` (cellule 4 : `int(num_zero_smbtogive * 0.55)`, `np.random.choice` sans graine) ; le taux de zéros de ~78 % cité à l'étape 7 vient du commentaire de `NeuralModelTrainer.kt` sur le corpus SMB du 2026-10-15, pas d'une mesure sur le corpus résiduel du plugin, qui n'existe pas encore.
- **H5 — Aucune mesure d'énergie** n'est disponible dans l'arbre ; le budget du §3 est donc exprimé en temps mural et temps CPU, pas en mAh.
- **H6 — Les constantes du schedule basal divergent** de celles du SMB (`BasalMlTrainingCoordinator.kt` : intervalle 1 h, 80 lignes, filet 4 h, contre 6 h / 200 / 24 h côté SMB). Cette spec retient le schedule **SMB**, conformément à la consigne « la machinerie absorbée est le précédent », mais le choix entre les deux lignées n'est pas tranché par un document de l'arbre.

## Dépendances vers les autres specs (référencées, non redéfinies)

- **SPEC 1** — table d'échantillons : schéma versionné, fenêtre et provenance `NATIVE` / `RECONSTRUCTED_*`, marqueurs de phase, de régime et d'ombre d'intervalle, champs baseline et délivré, domaines par feature, filtres bootstrap à l'import. Cette spec ne consomme que ces éléments, aux étapes 1 à 5.
- **SPEC 3** — format de modèle neutre versionné (`ModelSpec`) : sérialisation des poids, des constantes de normalisation de l'étape 9, du chaînage parent, et des champs figés de distillation du §5. Cette spec produit le contenu ; la SPEC 3 en définit les octets.
- **SPEC 4** — protocole de test, portes d'activation et registre : promotion hebdomadaire au plus, évaluation sur le held-out des 7 derniers jours réservé à l'étape 8, verdicts dont `REJETE_PAR_LES_PORTES`, espaces candidat/actif du registre et remplacement du modèle actif. Cette spec ne promeut pas et ne remplace jamais l'actif.
- **SPEC 5** — points d'intégration dans le plugin AAPS : application du cap ±min(0,05 U ; 25 %) sur le chemin du tick, appel de `aimi_ml_predict_residual`, notification des événements de régime au planificateur du §3, et affichage de la dernière issue d'entraînement. Cette spec définit l'entraînement et la FFI ; la SPEC 5 définit leur branchement.

---

**Note de méthode pour l'agent parent :** travail en lecture seule intégralement respecté (aucun commit, aucun fichier du repo ou du workspace modifié). Les deux inconnues qui peuvent forcer une révision mineure à réception des autres specs sont H1 (valeur réelle de `N` et noms de champs de la SPEC 1 — impact limité à l'instanciation du §1 étape 10 et aux noms de colonnes des tampons FFI du §2) et la confirmation, côté SPEC 4, que la règle R-CB reprise au §4 (un rejet de porte n'alimente jamais le disjoncteur) s'applique aussi aux issues `NON_CONVERGENCE` / `NAN_ENTRAINEMENT` quand un modèle actif est en service — cette spec l'a étendue par analogie avec le précédent de `AimiSmbTrainer.kt`, qui ne la formule explicitement que pour les rejets de portes.

---

# SPEC 3 — Format du modèle AIMI (format neutre et versionné)

**Statut :** spécification normative, prête à implémenter. Lecture seule effectuée sur `~/scratch-aimi-tip` @ `dff1b419` (`kmp-aimi-migration-study`) et sur `~/workspace/aimi-pebble-continuity/BASE.md`. Aucun fichier du repo modifié.

**Faits vérifiés dans l'arbre (base des choix ci-dessous) :**
- `AimiNeuralNetwork` (`plugins/aps/.../aimiNeuralNetwork.kt`) : 1 couche cachée, sérialisation **JSON texte** avec champs `schemaVersion` (= **2**, constante), `inputSize`, `hiddenSize`, `outputSize`, `weightsInputHidden`, `biasHidden`, `weightsHiddenOutput`, `biasOutput`, `inputMean`, `inputStd` — poids en **double JSON**. Rejet **strict** : `fromJsonString` retourne `null` si `schemaVersion != 2`, et `null` sur toute exception de parse. Forward actuel en `Double`, LeakyReLU, normalisation z-score, `std` dégénéré (≤ 1e-6 ou non fini) remplacé par **1,0**.
- `AimiNeuralModelStore` : chargement cible puis `.bak`, sonde de finitude sur entrée zéro, « pas de modèle » est un état valide et sûr.
- `UamTfliteCorpus` (`tfliteParity/`) : **67 vecteurs**, chacun = **19 mots `Int`** (18 bits d'entrée float32 + 1 mot de sortie Android) ; vecteur 0 = zéros, 1 = uns, 2..19 = vecteurs unitaires, 20..66 = 47 tirages LCG (graine `0x00C0FFEE`, multiplicateur 1664525, incrément 1013904223, 24 bits, mappés `u/16777216f*4f-2f`). Modèle figé par `MODEL_SHA256` et `MODEL_HEX` embarqué.
- `modelUAM.tflite` : **4 504 octets**, graphe vérifié par parse FlatBuffers : entrée `[1,18]` → normalisation (soustraction + division, 18 moyennes + 18 échelles) → Dense **18→9** ReLU → **9→5** ReLU → **5→2** ReLU → **2→1** + **PReLU** finale (alpha scalaire). Poids 219 (162+45+10+2), biais 17 (9+5+2+1), normalisation 36, alpha 1 = **273 floats**. Divergence historique documentée dans le corpus : arm64 vs x86_64 TFLite = 18/67 identiques, max 56 ULP — c'est la justification du forward restreint §(e).
- `SmbRefinementFeatureSchema` : `INPUT_SIZE = 21` (10 base + 4 latentes + 3 mode + 3 causales + 1 tendance), valeurs neutres nommées par feature (ex. `circadianSiFactor → 1,0`, `patientModeMealBias → 0,45`, `causalLearningQuality → 1,0`).
- Pebble (`BASE.md`) : étudiant int8, inférence seule, features montre uniquement (masquées dès la distillation), journal de décisions append-only (séquence monotone, version du modèle journalisée par décision), resynchro BLE par chunks avec reprise sur numéro de séquence et fusion idempotente, **jeton d'autorité** (écrivain unique).

---

## (a) Conteneur — tranché : binaire à en-tête fixe + sections typées longueur-valeur

- **Binaire, pas textuel.** Pebble `no_std` sans allocateur riche : un parseur JSON (celui du format maison actuel) y est exclu ; le binaire se lit par décalages sur un `&[u8]` en place, zéro copie, zéro allocation.
- Le débogage humain est assuré **hors artefact** : tout artefact s'accompagne, côté téléphone uniquement, d'un manifeste JSON diagnostique généré par le chargeur Rust (§d, lecteur Kotlin) ; l'artefact lui-même ne contient que des noms de features en ASCII (§b) pour rester lisible en hexdump.
- Taille : le JSON maison stocke chaque poids en double texte (~17 caractères) ; le binaire stocke 4 octets (enseignant) ou 1 octet (étudiant), condition pour tenir l'étudiant dans ~2 Ko (§b).

**Règles gravées :** endianness **little-endian partout** (natif ARM Cortex-M et ARM64/x86 téléphone, aucune conversion). Alignement : l'en-tête fixe fait 48 octets ; chaque section commence sur un offset multiple de **4** ; tout payload est complété par des octets **0x00** jusqu'au multiple de 4 ; les champs multi-octets ne sont jamais à cheval sur un padding. Aucun champ n'exige un alignement 8 (les `u64`/`i64` sont lus par copie de bytes, jamais par transmutation de pointeur). Longueurs maximales gravées : fichier enseignant ≤ **65 536** octets, fichier étudiant ≤ **8 192** octets, features ≤ **64**, couches ≤ **8**, largeur de couche ≤ **128**, paramètres totaux ≤ **32 768**.

## (b) Structure complète de l'artefact, dans l'ordre

### B.0 En-tête fixe — 48 octets, offset 0

| Offset | Champ | Type | Valeur / règle |
|---|---|---|---|
| 0 | Chaîne magique | 8 octets | **`AIMI\x1AMDL`** = hex `41 49 4D 49 1A 4D 44 4C` |
| 8 | `format_version` | u16 | **1** pour cette spécification |
| 10 | `header_len` | u16 | **48** |
| 12 | `total_len` | u32 | Longueur totale du fichier, en-tête et intégrité incluses ; doit égaler la taille réelle du buffer |
| 16 | `inference_spec_version` | u16 | **1** (sémantique du forward, §e) |
| 18 | `feature_schema_version` | u16 | **1** en V1 |
| 20 | `artifact_kind` | u8 | 1 = ENSEIGNANT, 2 = ÉTUDIANT |
| 21 | `precision` | u8 | 1 = FLOAT32, 2 = INT8. ENSEIGNANT ⇒ 1, ÉTUDIANT ⇒ 2, toute autre combinaison rejetée |
| 22 | `flags` | u16 | Bit 0 : `HAS_STUDENT_LINK` (étudiant uniquement). Autres bits : 0, ignorés en lecture |
| 24 | `teacher_model_version` | u64 | Version monotone de production de l'enseignant (compteur d'entraînement, SPEC 2) ; pour un étudiant : version de **son** enseignant |
| 32 | `student_spec_version` | u16 | 0 pour un enseignant ; **1** pour un étudiant V1 (règles de distillation/quantification) |
| 34 | Réservé | 6 octets | 0x00 |
| 40 | `artifact_id` | u64 | Identifiant de production (tiré de la graine d'entraînement et du compteur, SPEC 2) ; deux artefacts de même `teacher_model_version` et d'`artifact_id` différent sont un conflit, §(c) |

### B.1 Cadre de section (toutes sections)

En-tête de section de **8 octets** : `section_type` u16, `section_flags` u16, `payload_len` u32 (hors en-tête et hors padding). Bit 15 de `section_flags` = **OPTIONNELLE_IGNORABLE** ; bit 14 = **CRITIQUE**. Ordre obligatoire des sections connues : `FEATURE_SCHEMA` → `ARCHITECTURE` → `NORMALIZATION` → `WEIGHTS` → `TRAINING_META` → `STUDENT_LINK` (étudiant seul) → extensions optionnelles éventuelles → `INTEGRITY` (toujours dernière, exactement une).

### B.2 `FEATURE_SCHEMA` — type `0x0002`, critique

Payload : en-tête 8 octets (`feature_count` u16, `descriptor_len` u16 = **40**, `feature_schema_version` u16 — doit égaler l'en-tête fixe, `reserved` u16 = 0), puis `feature_count` descripteurs de **40 octets** :

| Champ | Type | Règle |
|---|---|---|
| `feature_id` | u16 | Identifiant **stable et jamais réutilisé** (registre de la SPEC 1) ; unique dans le schéma |
| `position` | u16 | Position dans le vecteur d'entrée ; doit valoir exactement l'index du descripteur (0..N−1, sans trou) |
| `group` | u8 | 0 = `CORE_V1`, 1 = `CONTEXT_V1`, 2 = `WATCH_STATE_V1`, 3 = `PHYSIO` (interdit en schéma v1, introduit en v2, §f), 4..255 réservés |
| `feature_flags` | u8 | Bit 0 : `WATCH_SUBSET` (membre du sous-ensemble montre) ; bit 1 : `REQUIRED` |
| `unit_code` | u8 | 0 = sans unité, 1 = mg/dL, 2 = mg/dL/5 min, 3 = U, 4 = U/h, 5 = probabilité [0,1], 6 = ratio, 7 = min, 8 = cyclique [−1,1], 9 = g |
| `reserved` | u8 | 0 |
| `neutral_value` | f32 (bits) | Valeur substituée en cas d'absence ; **obligatoire, finie, jamais NaN** (un neutre absent est impossible par construction : le champ est de taille fixe) |
| `name` | 24 octets ASCII | Nom stable (ex. `bg`, `endogenousGlucoseDrive`), complété par 0x00, non terminé obligatoirement |
| `reserved2` | 4 octets | 0x00 |

Pour un étudiant : toute feature consommée par l'étudiant a `WATCH_SUBSET` = 1, et l'étudiant ne déclare **que** des features `WATCH_SUBSET` (les features téléphone-seules sont masquées à la distillation, conformément à BASE.md — elles n'apparaissent pas dans son schéma, qui est donc un sous-schéma positionnel : les positions de l'étudiant sont **ses propres positions 0..M−1**, et la correspondance avec les positions enseignant est portée par `feature_id`, jamais par la position).

### B.3 `ARCHITECTURE` — type `0x0003`, critique

Payload : en-tête 8 octets (`layer_count` u16, `reserved` u16, `total_param_count` u32), puis descripteurs de couche de **16 octets** : `in_dim` u16, `out_dim` u16, `activation` u8 (0 = `LINEAR`, 1 = `RELU`, 2 = `PRELU` — enseignant seul), `has_bias` u8 (toujours 1 en v1), `prelu_alpha_count` u16 (0 sauf PRELU : `out_dim` alphas, ou 1 alpha partagé si `out_dim` = 1 comme dans le graphe UAM), `param_count` u32, `reserved` 4 octets. Contraintes : `in_dim` de la couche 0 = `feature_count` ; `in_dim` de la couche k = `out_dim` de la couche k−1 ; dernière couche `out_dim` = **1** (la tête d'écart) et activation `LINEAR` ; somme des `param_count` = `total_param_count`.

**Architectures de référence V1 (normatives pour le chiffrage, déclarées — non figées — par la section) :**
- Enseignant V1 : **21 → 32 → 16 → 1**, activations RELU, RELU, LINEAR. Poids 672 + 512 + 16 = 1 200 ; biais 32 + 16 + 1 = 49 ; total **1 249 paramètres**. *(Supersédé pour la V1 par l'architecture de la SPEC 2 — voir la consolidation : enseignant V1 = N→16→8→1. Le format déclare l'architecture, il ne la fige pas.)*
- Étudiant V1 : **21 → 16 → 8 → 1**, activations RELU, RELU, LINEAR (PRELU **interdit** à l'étudiant : la requantification d'une pente négative non unitaire exigerait un second multiplicateur par couche ; la distillation doit produire un étudiant ReLU). Poids 336 + 128 + 8 = **472** ; biais **25**.

### B.4 `NORMALIZATION` — type `0x0004`, critique

Payload : `feature_count` u16 (doit égaler B.2), `reserved` u16, puis par feature, **dans l'ordre du schéma** : `mean` f32, `std` f32. Règles de production (héritées du code vérifié) : le producteur applique **avant écriture** la règle maison — `std` non fini ou ≤ 1e-6 est remplacé par **1,0**, `mean` non fini par **0,0** ; l'artefact ne contient donc que des valeurs finies avec `std` > 1e-6, et le lecteur **rejette** tout écart (§c) au lieu de corriger. Le forward calcule `z = (x − mean) / std` en **division f32** (jamais multiplication par un inverse précalculé : l'écart dépasserait 1 ULP).

### B.5 `WEIGHTS` — type `0x0005`, critique — **même conteneur pour les deux précisions (tranché)**

Justification : enseignant et étudiant partagent en-tête, schéma, architecture et normalisation ; un conteneur frère dupliquerait ces quatre sections et la matrice de compatibilité, pour un seul payload différent. La section porte donc un sous-en-tête de **16 octets** : `precision` u8 (doit égaler l'en-tête fixe), `layer_count` u8, `reserved` u16, `total_weight_count` u32, `total_bias_count` u32, `reserved2` u32.

Ordre de stockage des poids, les deux précisions : **par couche croissante, en ligne majeure par neurone de sortie** — `W[o][i]`, `o` majeur, `i` croissant — suivi des biais de la couche. (Écart assumé et documenté avec le JSON maison, qui stocke `weightsInputHidden[i][h]` transposé : le nouvel ordre est celui du produit scalaire séquentiel du forward, §e.)

- **FLOAT32 (enseignant)** : poids f32 puis biais f32, par couche. V1 : 1 249 × 4 = **4 996 octets** de données, payload 5 012 octets. *(Recalculé à l'architecture SPEC 2 dans la consolidation.)*
- **INT8 (étudiant)** : par couche, un en-tête de quantification de **32 octets** — `weight_count` u32, `bias_count` u32, `weight_scale` f32, `input_scale` f32, `output_scale` f32, `requant_multiplier` i32 (multiplicateur fixe Q31, dans [2³⁰, 2³¹)), `requant_shift` i8 (0..31), `reserved` 3 octets, `bias_scale` f32 (= `input_scale × weight_scale`, stocké, jamais recalculé par le lecteur), `reserved2` 4 octets — puis poids **i8 symétriques** (point zéro 0, saturation [−128, 127]), padding 4, puis biais **i32** (= arrondi de `biais_float / bias_scale`). V1 : en-têtes 3 × 32 = 96 + poids 472 + biais 25 × 4 = 100 + sous-en-tête 16 = **684 octets**.

Arithmétique étudiante gravée (identique simulateur téléphone et runtime montre) : entrée quantifiée `q = saturer_i8(arrondi_pair(z / input_scale_couche0))` ; accumulateur **i32** `acc = Σ q_in[i] × w[i] + biais_i32`, accumulation en ordre `i` croissant, débordement i32 = défaut de production (le producteur doit garantir |acc| < 2³¹, le lecteur ne vérifie pas par inférence) ; requantification `y = saturer_i8(décalage_arrondi_pair(acc × requant_multiplier, requant_shift))` où `décalage_arrondi_pair(p i64, s)` vaut `p` si `s` = 0, sinon arrondi **au plus proche, pair en cas d'égalité**, sur `p >> s` ; RELU appliqué **après** requantification (`max(y, 0)`, le zéro symétrique rend l'opération exacte). Dernière couche : requantification vers un **i32 canonique** `out_q` (même formule, sans saturation i8), sortie réelle = `out_q × output_scale` (f32). C'est `out_q`, pas le float, qui est comparé bit-à-bit en conformité (§e).

### B.6 `TRAINING_META` — type `0x0006`, critique, payload fixe **128 octets**

`dataset_fingerprint` 32 octets (SHA-256 du manifeste de dataset de la SPEC 2), `train_window_start_ms` i64, `train_window_end_ms` i64 (UTC), `training_journal_id` 16 octets (UUID du journal d'entraînement de la SPEC 2), `gate_p99_error` f32, `gate_max_error` f32 (métriques de porte résumées : pour un enseignant, sa porte de publication ; pour un étudiant, l'erreur enseignant/étudiant mesurée **avant clamp**, §c), `gate_passed` u8 (0/1), `reserved` 3 octets, `training_seed` u64, `rust_engine_version` u32 (semver packed `major<<16 | minor<<8 | patch`) + `rust_engine_build` u32, `created_at_ms` i64, `teacher_model_version` u64 (redondant avec B.0, contrôle croisé obligatoire), réservé à 128 octets par des zéros.

### B.7 `STUDENT_LINK` — type `0x0007`, critique si présente, payload fixe **64 octets** (étudiant seul, obligatoire)

Le **triple de versions** et le lien à l'enseignant : `teacher_format_version` u16, `teacher_inference_spec_version` u16, `teacher_feature_schema_version` u16, `student_spec_version` u16 (doit égaler B.0), `teacher_model_version` u64 (doit égaler B.0), `teacher_crc32c` u32 (somme de l'artefact enseignant source), `teacher_sha256` 32 octets, réservé 12 octets. La montre ne vérifie que le triple + `teacher_crc32c` (le SHA-256 est vérifié par le téléphone avant envoi).

### B.8 `INTEGRITY` — type `0x00FF`, critique, dernière section, payload **16 octets**

`algorithm` u8 = **1 = CRC-32C (Castagnoli)** — polynôme réfléchi `0x82F63B78`, init `0xFFFFFFFF`, xor final `0xFFFFFFFF`, calcul bit-à-bit ou table 256 entrées : choisi parce qu'il tient en `no_std` sans dépendance, sans état, en O(n) avec 0 octet de RAM hors table optionnelle de 1 Ko en flash —, `reserved` 3 octets, `crc32c` u32, `covered_len` u32, `reserved2` u32. **Portée exacte :** tous les octets du fichier depuis l'offset 0 jusqu'au dernier octet précédant l'en-tête de la section `INTEGRITY` (en-tête fixe, en-têtes de sections, payloads **et paddings** inclus), soit `covered_len` octets. Le CRC détecte la corruption ; il n'est **pas** une signature — l'authenticité du transfert repose sur le canal BLE appairé et le jeton d'autorité (BASE.md), hors périmètre de cette spécification.

### B.9 Tailles attendues V1 (extensions optionnelles = 0)

| Section | Enseignant V1 | Étudiant V1 |
|---|---|---|
| En-tête fixe | 48 | 48 |
| `FEATURE_SCHEMA` (8 + 8 + 21×40) | 856 | 856 |
| `ARCHITECTURE` (8 + 8 + 3×16) | 64 | 64 |
| `NORMALIZATION` (8 + 4 + 21×8) | 180 | 180 |
| `WEIGHTS` (8 + payload) | 5 020 | 692 |
| `TRAINING_META` (8 + 128) | 136 | 136 |
| `STUDENT_LINK` (8 + 64) | — | 72 |
| `INTEGRITY` (8 + 16) | 24 | 24 |
| **Total** | **6 328 octets (~6,2 Ko)** | **2 072 octets (~2,0 Ko)** |

*(Table calculée par l'auteur de la SPEC 3 à 21 features et aux architectures de référence B.3 ; les tailles recalculées à N = 20 et à l'architecture SPEC 2 figurent dans la consolidation : enseignant ≈ 3 208 octets, étudiant ≈ 2 008 octets à sous-ensemble montre plein.)*

L'étudiant tient dans la cible 1–3 Ko et dans un transfert BLE par chunks (à titre de repère : 104 chunks de 20 octets utiles, ~11 chunks à 185 octets utiles — le protocole de chunking lui-même reste celui de BASE.md, non redéfini ici).

## (c) Compatibilité et rejet — exhaustif, jamais d'exécution partielle

**Principe gravé :** la validation est **totale et préalable** — un lecteur valide l'intégralité de l'artefact (structure, versions, intégrité, schéma, architecture, finitude) **avant** la première multiplication. Tout échec ⇒ rejet complet avec **un** code d'erreur, aucun état partiel conservé, aucune lecture « au mieux », aucun repli silencieux vers un sous-ensemble de sections. Le repli sûr n'est pas dans le lecteur : c'est l'appelant qui, sur rejet, applique la baseline pure (SPEC 1/5).

**Codes d'erreur (enum partagé Rust/Kotlin, valeurs gravées) :** `E_MAGIC` (0x01), `E_TRUNCATED` (0x02, buffer plus court que `total_len` ou qu'une `payload_len`), `E_TRAILING_BYTES` (0x03, octets après `INTEGRITY`), `E_FORMAT_VERSION_TOO_NEW` (0x04), `E_FORMAT_VERSION_OBSOLETE` (0x05), `E_INFERENCE_SPEC_TOO_NEW` (0x06), `E_INFERENCE_SPEC_OBSOLETE` (0x07), `E_KIND_PRECISION_MISMATCH` (0x08), `E_SECTION_MISSING` (0x09), `E_SECTION_DUPLICATE` (0x0A), `E_SECTION_ORDER` (0x0B), `E_SECTION_UNKNOWN_CRITICAL` (0x0C), `E_SIZE_LIMIT` (0x0D, dépassement d'un plafond §a), `E_CRC_MISMATCH` (0x0E), `E_FEATURE_SCHEMA_VERSION` (0x0F), `E_FEATURE_UNKNOWN_ID` (0x10), `E_FEATURE_ORDER` (0x11, `position` ≠ index, trou, ou doublon d'`feature_id`), `E_FEATURE_NEUTRAL_INVALID` (0x12, neutre non fini), `E_FEATURE_GROUP_UNKNOWN` (0x13), `E_ARCH_INCONSISTENT` (0x14, chaîne de dimensions rompue, sortie ≠ 1, PRELU chez l'étudiant, activation inconnue), `E_NORM_INVALID` (0x15, mean/std non finis ou std ≤ 1e-6), `E_WEIGHTS_NONFINITE` (0x16, enseignant seul), `E_WEIGHTS_COUNT` (0x17, comptes ≠ architecture), `E_META_INCONSISTENT` (0x18, redondances B.0/B.6/B.7 contradictoires), `E_STUDENT_LINK_MISSING` (0x19), `E_TEACHER_TRIPLE_MISMATCH` (0x1A, § montre), `E_PRECISION_NOT_SUPPORTED` (0x1B, lecteur étudiant recevant du FLOAT32, ou l'inverse demandé explicitement).

**Matrice lecteur × version.** Soit un lecteur de `format_version` F, d'`inference_spec_version` S, de `feature_schema_version` C :
- `format_version` : accepté si **F−2 ≤ v ≤ F** (§f) ; v > F ⇒ `E_FORMAT_VERSION_TOO_NEW` ; v < F−2 ⇒ `E_FORMAT_VERSION_OBSOLETE`.
- `inference_spec_version` : accepté si **S−1 ≤ v ≤ S** ; au-dessus ⇒ `E_INFERENCE_SPEC_TOO_NEW` ; en dessous ⇒ `E_INFERENCE_SPEC_OBSOLETE`.
- `feature_schema_version` : règle du **préfixe append-only** (§f) : accepté si v ≤ C **et** les descripteurs de l'artefact forment un préfixe exact (mêmes `feature_id`, positions, groupes, unités, neutres) du schéma du lecteur, complété le cas échéant par le schéma propre de l'artefact pour ses positions propres ; v > C ⇒ `E_FEATURE_SCHEMA_VERSION` ; divergence dans le préfixe commun (id inconnu, ordre différent, neutre ou unité différents pour un même id) ⇒ `E_FEATURE_UNKNOWN_ID` / `E_FEATURE_ORDER` / `E_FEATURE_NEUTRAL_INVALID` selon le cas. Un artefact dont le schéma déclare une feature absente du registre du lecteur est rejeté, jamais ignoré : ignorer une entrée du modèle changerait la dose.
- Intégrité : CRC recalculé ≠ CRC stocké ⇒ `E_CRC_MISMATCH`, rejet avant tout usage, y compris avant l'affichage des métadonnées comme « valides » (§d).

**Règle montre (triple de versions).** L'étudiant embarqué n'est **activé** sur la montre que si son triple — (`teacher_model_version`, `feature_schema_version`, `student_spec_version`) de B.0/B.7 — correspond **exactement** au triple annoncé par le manifeste de synchronisation qui accompagne le transfert (mécanique de chunks, d'acquittements et de reprise : BASE.md, non redéfinie ici). Discordance ⇒ `E_TEACHER_TRIPLE_MISMATCH` : l'étudiant reçu est détruit, l'étudiant précédemment activé reste en service (ou la coquille déterministe seule si aucun n'a jamais été activé), et le rejet est journalisé. L'activation est **atomique** (un étudiant partiellement transféré ou validé n'existe jamais à l'état actif) et n'intervient que dans le cadre du transfert d'état conduit par le détenteur du **jeton d'autorité** ; chaque décision du journal append-only enregistre le triple et le `crc32c` de l'étudiant réellement utilisé, de sorte que la fusion idempotente côté téléphone (colonne de provenance, BASE.md) peut rattacher chaque décision à un artefact unique. **Porte de synchronisation (budget d'erreur) :** avant activation, le téléphone compare enseignant et étudiant sur le jeu de porte de la SPEC 4 ; l'étudiant n'est synchronisable que si **p99 ≤ 0,005 U et max ≤ 0,025 U avant clamp** ; les valeurs mesurées sont celles portées par `TRAINING_META.gate_*` de l'étudiant, et un étudiant dont `gate_passed` = 0 est rejeté par la montre avec `E_META_INCONSISTENT`.

**Extensibilité sans bump :** une section inconnue dont le bit `OPTIONNELLE_IGNORABLE` est posé est sautée par sa `payload_len` (c'est le seul mécanisme d'extension) ; à l'intérieur de `TRAINING_META` et `STUDENT_LINK`, les octets réservés mis à zéro peuvent être redéfinis par une révision de spécification sans bump **uniquement** en queue de payload et sans changer les offsets existants. **Impose un bump de `format_version` :** changement de l'en-tête fixe, de la taille d'un descripteur, de l'ordre de stockage des poids, de l'algorithme ou de la portée du CRC, des plafonds §a. **Impose un bump d'`inference_spec_version` :** tout changement de la sémantique du forward ou de l'arithmétique int8. **Impose un bump de `student_spec_version` :** tout changement des règles de quantification/distillation à format constant.

## (d) Les trois lecteurs

### D.1 Rust téléphone — lecteur de référence (enseignant + étudiant)

Rôle : **seul exécutant sur le chemin de dose côté téléphone**. Il lit l'enseignant FLOAT32 (forward §e) et l'étudiant INT8 via le **simulateur int8** : le même code d'arithmétique entière que le runtime Pebble, compilé depuis le même crate `no_std` partagé (parité par construction, prouvée en plus par §e). Validation préalable complète (§c, tous codes) à chaque chargement d'artefact ; le CRC n'est pas revérifié à chaque inférence, mais l'est à chaque (re)chargement et après chaque écriture du store. Budgets : chargement + validation d'un enseignant V1 < **1 ms**, forward enseignant V1 < **50 µs**, forward étudiant simulé < **10 µs**, mémoire : artefact en mémoire tel quel + 2 tampons de couche de 128 f32/i8 = **< 8 Ko** hors artefact.

### D.2 Kotlin téléphone — **LECTURE SEULE, diagnostic et affichage, jamais sur le chemin de dose (tranché)**

Rôle : parser l'en-tête fixe, `FEATURE_SCHEMA`, `ARCHITECTURE`, `TRAINING_META`, `STUDENT_LINK` et vérifier le CRC-32C, dans le seul but d'afficher « modèle présent / version / enseignant lié / porte : p99, max / rejeté : `E_…` » et d'alimenter l'Auditor. Il ne contient **aucun forward** (ni float, ni int8) : pas d'API `predict`, et ses vecteurs de conformité (§e) ne portent que des résultats d'analyse (succès + champs, ou code d'erreur). Justification : le cadre arrêté fait du Rust le moteur unique ; un forward Kotlin — fût-il « shadow » ou « secours » — recréerait exactement la double implémentation que le format neutre supprime, avec le risque historique du code maison (forward `Double` + LeakyReLU ≠ forward de référence f32). **Conséquence gravée si le noyau Rust ne charge pas** (bibliothèque native absente, échec JNI/UniFFI) : l'ajustement ML vaut **0** et la dose est la **baseline déterministe pure** — le même état sûr que « pas de modèle » du store actuel ; le Kotlin continue d'afficher l'état des artefacts, la synchronisation montre est suspendue (la montre poursuit avec son dernier étudiant activé, sous sa coquille et sa décroissance d'influence, BASE.md), et l'incident est journalisé. Aucun contournement par le Kotlin n'est autorisé.

### D.3 Rust Pebble — runtime montre (étudiant seul)

Rôle : lire, valider et exécuter **uniquement** des artefacts ÉTUDIANT/INT8 ; tout FLOAT32 ⇒ `E_PRECISION_NOT_SUPPORTED`. Validation complète (§c) **à l'activation** (réception du dernier chunk), pas à chaque cycle ; à chaque cycle, seuls sont revérifiés : drapeau « étudiant activé », triple courant, compteur de séquence du journal. Contraintes `no_std` gravées : **zéro allocation dynamique** — l'artefact reste en flash et est lu en place par tranches ; espace de travail statique borné : tampon d'entrée ≤ 64 × i8, deux tampons de couche ≤ 128 × i8, accumulateurs ≤ 128 × i32, soit **≤ 1 Ko de RAM de travail** et **≤ 1 Ko de pile**, artefact copié en RAM : **0 octet** (plafond fichier 8 192 octets si une copie s'avérait imposée par la plateforme, à déclarer comme écart). Budgets : validation d'activation d'un étudiant V1 (2 072 octets, CRC inclus) < **5 ms**, inférence V1 (472 MAC i32) < **1 ms** par cycle de 5 min — négligeable devant le budget BLE. En cas de rejet : §(c), règle montre.

## (e) Suite de vecteurs de conformité

**Forward de référence gravé (`inference_spec_version` 1) :** tout en **f32 IEEE-754, arrondi au plus proche pair**, z-score par division (§B.4), accumulation par couche dans l'ordre `acc = biais ; pour i croissant : acc = acc + W[o][i] × z[i]` en **multiplication puis addition séparées — contraction FMA interdite**, `fast-math` interdit, aucun `f64` dans le forward ; RELU = `max(x, 0)`, PRELU = `x ≥ 0 ? x : alpha × x`. Ces règles, et elles seules, définissent un « moteur conforme ».

**Tolérances gravées :** enseignant float : **≤ 1 ULP** par sortie entre le moteur testé et la référence stockée (la distance ULP est celle, à espace ordonné, de `UamFloatBits.kt` vérifié dans l'arbre) — le lecteur Rust de référence doit en pratique sortir à 0 ULP sur ARM64 et x86_64 en CI, tout écart de 1 ULP y est toléré mais journalisé ; étudiant int8 : **identité bit-à-bit** de `out_q` i32 et de toutes les sorties de couche requantifiées (tolérance zéro, l'arithmétique est entière et entièrement spécifiée §B.5) ; lecteur Kotlin : identité du résultat d'analyse (champs ou code d'erreur).

**Structure d'un vecteur :** référence de l'artefact figé (son CRC-32C + son SHA-256), entrées **en bits hexadécimaux f32** (jamais en décimal arrondi — patron `UamTfliteCorpus`), sorties attendues : bits f32 (enseignant) et/ou `out_q` i32 + sorties de couche i8 (étudiant). **Format de fichier et lieu :** un fichier texte **JSON Lines** par suite — `plugins/aps/src/tfliteParity/aimiModelVectorsV1.jsonl` — à côté des artefacts figés eux-mêmes, `teacher_v1.aimi` et `student_v1.aimi`, versionnés dans le repo (patron du `modelUAM.tflite` + `MODEL_HEX` actuels : l'artefact de référence est un fichier du repo, identifié par son empreinte).

**Jeux requis et provenance (patron des 67 vecteurs UAM, étendu) :** minimum **128 vecteurs enseignant** et **128 vecteurs étudiant appariés** (mêmes entrées) : 1 vecteur nul, 1 vecteur « tout neutre » (chaque feature à sa valeur neutre du schéma), N vecteurs unitaires (un par feature, N = 21 en V1 selon le gabarit de l'auteur ; N = 20 selon le registre SPEC 1 — voir consolidation), 47 tirages du **même LCG** que le corpus UAM (graine `0x00C0FFEE`, mêmes constantes, même mappage, appliqué aux entrées brutes avant z-score), et le solde (≥ 57) tiré de **replays réels** du corpus d'entraînement (SPEC 1/2) couvrant hypo, cible, hyper, post-repas et nuit — aucune entrée synthétique au-delà des trois premiers groupes. Jeu de porte enseignant/étudiant séparé : **512 replays** pour la mesure p99/max du §(c) (SPEC 4), distinct de la suite de conformité.

**Règle de bascule :** les sorties attendues ne sont régénérées que par un **acte explicite** — commande dédiée de l'outillage modèle, commit séparé ne touchant que la suite et les artefacts figés, message nommant la cause (changement d'`inference_spec_version`, de crate de référence, ou d'artefact figé) — jamais comme effet de bord d'un test, d'un build ou d'un changement d'implémentation du forward. Un forward modifié qui fait échouer la suite est, jusqu'à cet acte, un forward **non conforme**, pas une nouvelle référence.

## (f) Évolution du format

- **Entrée d'un groupe post-V1 (physio) :** les nouvelles features reçoivent des `feature_id` neufs (jamais réutilisés, jamais de changement d'unité ou de neutre pour un id existant — un tel changement = **nouvel id**), sont **ajoutées en fin de schéma** (positions strictement croissantes, aucune insertion ni réordonnancement), groupe `PHYSIO` = 3, et `feature_schema_version` passe à **2**. Les artefacts V1 restent valides : par la règle du préfixe (§c), un lecteur en schéma v2 lit un artefact v1 dont le schéma est un préfixe exact du sien (le producteur de features v2 alimente le modèle v1 sur ses 21 premières positions — 20 selon le registre SPEC 1 —, stables par construction) ; un lecteur resté en v1 rejette proprement l'artefact v2 (`E_FEATURE_SCHEMA_VERSION`) plutôt que de l'exécuter amputé. Un étudiant v2 ne déclare que ses features `WATCH_SUBSET`, physio montre incluses si elles y sont observables, toujours par `feature_id`.
- **Croissance d'architecture :** le format **déclare** l'architecture (B.3), il ne la fige pas : nombre de couches, largeurs, activations parmi l'enum, présence de PRELU enseignant peuvent grandir librement dans les plafonds §a (8 couches, largeur 128, 32 768 paramètres) sans aucun bump. Dépasser un plafond, ajouter une activation ou un type d'opération ⇒ bump d'`inference_spec_version` (et de `format_version` si la déclaration change de forme).
- **Politique de versions (qui incrémente quoi) :** `format_version` — gardien de la spécification de format (cette SPEC), incrémenté sur changement cassant de conteneur (§c) ; `inference_spec_version` — gardien du moteur Rust, incrémenté sur tout changement de sémantique du forward ou de l'arithmétique int8 ; `feature_schema_version` — SPEC 1, incrémenté à chaque ajout append-only au registre de features ; `student_spec_version` — SPEC 4, incrémenté sur changement des règles de distillation/quantification ; `teacher_model_version` — SPEC 2, compteur monotone de production, jamais décrémenté ni réutilisé. **Rétro-compatibilité de lecture garantie : 2 versions de format en arrière** (un lecteur F lit F, F−1, F−2), **1 version de spécification d'inférence en arrière**, et **toute la lignée append-only des schémas de features** par la règle du préfixe. Au-delà : rejet propre par le code nommé, et l'appelant retombe sur la baseline — jamais sur une lecture dégradée.

---

## Hypothèses non vérifiées dans l'arbre

1. **Aucun code Rust n'existe dans l'arbre extrait** (ni `.rs` ni `Cargo.toml` trouvés) : le crate partagé téléphone/Pebble, son interface JNI/UniFFI et ses budgets mesurés sont des cibles de cette spécification, pas des faits du repo.
2. La **liste exacte des 21 features V1** du nouveau plugin n'est pas dans l'arbre : le chiffrage reprend les 21 positions du `SmbRefinementFeatureSchema` existant comme gabarit ; les `feature_id`, noms, unités et neutres normatifs relèvent de la SPEC 1 (qui a figé 20 features F01–F20 — voir consolidation).
3. Les **architectures de référence V1** (enseignant 21→32→16→1, étudiant 21→16→8→1) sont des choix de cette spécification pour le chiffrage ; le code actuel utilise une couche cachée unique (défaut 8 dans `NeuralModelTrainer`) et le graphe UAM 18→9→5→2→1 — aucun des deux n'est l'architecture du nouveau plugin. L'architecture normative de l'enseignant est celle de la SPEC 2 (N→16→8→1).
4. Caractéristiques Pebble Time 2 reprises de BASE.md (flash 32 Mo, Cortex-M33) sans vérification matérielle indépendante ; les budgets RAM/temps du §D.3 sont des plafonds à valider sur cible.
5. Le CRC-32C est un choix de cette spécification ; l'arbre n'en contient pas d'usage pour les modèles (le corpus UAM utilise SHA-256, conservé ici pour l'identification hors montre).

## Dépendances (référencées, non redéfinies)

- **SPEC 1** (données et features) : registre des `feature_id`, noms, unités, neutres, groupes ; plafond de l'ajustement (« clamp ») auquel le budget d'erreur du §(c) se réfère ; provenance des replays des §(e).
- **SPEC 2** (jeu de données et journal d'entraînement) : manifeste de dataset dont B.6 porte l'empreinte, `training_journal_id`, fenêtre d'entraînement, graine, compteur `teacher_model_version`.
- **SPEC 4** (distillation et porte) : production de l'étudiant, jeu de porte de 512 replays, mesure p99/max portée par B.6, règles versionnées par `student_spec_version`.
- **SPEC 5** (intégration et repli) : comportement de l'appelant sur rejet (baseline pure), suspension de synchronisation en l'absence du noyau Rust, journalisation des décisions et des rejets côté téléphone.
- **BASE.md** (Pebble, non redéfini) : protocole de synchronisation BLE par chunks, journal de décisions append-only, jeton d'autorité, coquille de sécurité et décroissance d'influence de la montre.


---

# SPEC 4 — Plugin ML AIMI : test du modèle et porte d'activation

- **Statut** : spécification normative, prête à implémenter. Les valeurs sont arrêtées ; toute dérogation exige une révision écrite de la présente spec.
- **Périmètre** : validation d'un candidat, registre des modèles, porte d'activation (bootstrap, voie lente, rampe), surveillance post-activation et retour arrière du plugin ML AIMI V1.
- **Hors périmètre (référencés, non redéfinis)** : contextes et features (SPEC 1), table d'échantillons et journal d'entraînement (SPEC 2), format de modèle neutre versionné (SPEC 3), écrans dont l'écran d'état (SPEC 5).
- **Base de code vérifiée** : arbre extrait `~/scratch-aimi-tip`, branche `kmp-aimi-migration-study`, tip annoncé `dff1b419` (arbre sans métadonnées git : le tip n'a pas pu être revérifié par `git log`, seuls les fichiers ont été lus). Lecture seule : aucun fichier de cet arbre n'a été modifié.
- **Cadre arrêté, non rouvert** : moteur Rust ; V1 cœur sans physio ; baseline déterministe toujours calculée ; ML en ajustement borné, cap initial `±min(0,05 U ; 25 % de la dose baseline du tick)` ; phases bootstrap B0 import → B1 entraînement initial + validation rétrospective → B2 shadow live raccourci → B3 actif borné + rampe ; voie lente premier installateur : baseline journalisante 7 j → shadow 14 j → actif ; promotion champion/challenger hebdomadaire au plus ; anneau de rétention N = 3 avec rollback ; registre minimal JSON à côté des poids.

## 0. Faits vérifiés dans l'arbre (sources des constantes reprises)

| Fait | Valeur réelle | Fichier |
|---|---|---|
| Split en blocs (labels épars) | `BLOCK_SIZE = 12` lignes (1 ligne / 5 min ⇒ 1 bloc = 1 h) ; tout 5ᵉ bloc → validation : `(index / 12) % 5 == 4`, soit 20 % held-out entrelacé ; repli sur split chronologique 80/20 si un côté est vide | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/NeuralModelTrainer.kt` (`splitInBlocks`, `split80_20`) |
| Erreur held-out, tête continue (basal) | **MAE** contre la **médiane** des labels d'entraînement : `heldOutMaeAgainstConstant`, mode `MAE_VS_MEDIAN` ; ratio maximal `MAX_BASELINE_MAE_RATIO = 0.95` | `NeuralModelTrainer.kt` ; `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/learning/BasalMlTrainingCoordinator.kt` |
| Erreur held-out, tête éparse (SMB) | **RMSE** contre la **moyenne** des labels d'entraînement : `heldOutRmseAgainstMean`, mode `RMSE_VS_MEAN` ; ratio maximal `SMB_MAX_BASELINE_ERROR_RATIO = 0.95`. Raison écrite dans le code : le label SMB vaut 0 sur ≈ 78 % des lignes (corpus du 2026-10-15), sa médiane vaut 0 et « toujours répondre 0 » est imbattable en MAE (mesuré 1,10 en MAE contre 0,91 en RMSE pour un prédicteur sensé) | `NeuralModelTrainer.kt` ; `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/AimiSmbTrainer.kt` |
| Probes de publication | `passesPublishProbes` : (1) sortie finie sur l'entrée sonde, (2) sortie dans `outputRange` si fourni — y compris au bootstrap, (3) spread sur sondes à un axe ≥ `minOutputSpread` | `NeuralModelTrainer.kt` |
| Ancres cliniques fixes des sondes | `PROBE_BG_MGDL = [70,0 ; 140,0 ; 250,0]` mg/dL, partagées entre porte de publication et sonde runtime `answersToBg` ; jamais de percentiles du corpus | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/learning/BasalNeuralLearner.kt` (`ClinicalBgAnchors`) |
| Spread minimal, basal/T3C | `MIN_OUTPUT_SPREAD = 0.05` (unités du label, facteur multiplicatif) ; sonde runtime `PROBE_MIN_SPREAD = 0.05` | `BasalMlTrainingCoordinator.kt` ; `BasalNeuralLearner.kt` |
| Spread minimal, SMB | `SMB_MIN_OUTPUT_SPREAD = 0.05` U, mesuré **sur les lignes held-out** (`heldOutPredictionSpread` : moyenne du décile supérieur − moyenne du décile inférieur des prédictions held-out, `HELD_OUT_SPREAD_FRACTION = 0.10`), égal au clamp de correction runtime | `AimiSmbTrainer.kt` ; `NeuralModelTrainer.kt` |
| Plage de sortie SMB publiée | `SMB_OUTPUT_RANGE = 0,0..5,0` U | `AimiSmbTrainer.kt` |
| Clamp de correction runtime absorbé | `correctionClamp = min(0,05 U ; 25 % × predictedSmb)`, multiplié par `mlCorrectionFractionMultiplier()` du profil comportemental s'il existe ; `refine()` retombe sur la dose non corrigée si modèle absent, circuit ouvert, sortie non finie ou exception | `AimiSmbTrainer.kt` (`correctionClamp`, `refine`) |
| Circuit breaker entraînement | `TrainingCircuitBreaker` : `DEFAULT_MAX_FAILURES = 3` échecs consécutifs → ouvert `DEFAULT_COOLDOWN_MS = 6 h` ; reset au premier succès. Règle R-CB : un candidat rejeté par les portes ne compte comme échec que si **aucun** modèle n'est en service (`countGateRejectionAsBreakerFailure(modelInService) = !modelInService`) | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/TrainingCircuitBreaker.kt` ; `…/ml/AimiSmbTrainingSchedule.kt` ; `AimiSmbTrainer.kt` |
| Cadence d'entraînement SMB absorbée | `TRAIN_INTERVAL_MS = 6 h` entre tentatives ; `MIN_NEW_ROWS_TO_RETRAIN = 200` ; bypass si dernière tentative > `STALE_ATTEMPT_MS = 24 h` ; `MIN_TRAINING_SAMPLES = 10` lignes après filtre ; état persisté `smb_ml_training_state.json` | `…/ml/AimiSmbTrainingSchedule.kt` |
| Tolérance incumbent (à ne pas confondre) | `valLossTolerance` de `trainAndPublish` (défaut 1,0 ; tests à 1,05) est une **tolérance** — le candidat peut être jusqu'à 5 % *moins bon* que l'incumbent et publier — et `requireIncumbentBeat` est **désactivé** chez les deux têtes absorbées, parce que le ratchet de perte de validation contre un incumbent mort a gelé la tête basale 40 jours. Ce n'est **pas** la marge champion/challenger de la présente spec (§1, étape 1) | `NeuralModelTrainer.kt` ; `AimiSmbTrainer.kt` ; `BasalMlTrainingCoordinator.kt` |
| Publication atomique / store | `AimiNeuralModelStore.save` → `AimiStorage.replaceKeepingBackup` : écriture `.tmp` → rotation de l'actuel vers `.bak` → renommage atomique `.tmp` → cible. `load` essaie cible puis `.bak`, exige désérialisation + prédiction finie à la taille d'entrée attendue. `delete` supprime cible + `.bak` + `.tmp`. Façade SMB : fichier `aimi_smb_model.json` (`AimiSmbModelStore`). `BasalMlModelStore` est en lecture seule. Format réseau historique : `AimiNeuralNetwork.SCHEMA_VERSION = 2` | `…/ml/AimiNeuralModelStore.kt` ; `…/ml/AimiSmbModelStore.kt` ; `…/learning/BasalMlModelStore.kt` ; `…/aimiNeuralNetwork.kt` ; `…/utils/AimiStorage.kt` |
| Rejeu de décision (testkit) | `AimiTickCapture(input, state, models, expected)` sérialisable JSON, enveloppe « engine-replay-v1 », dans `plugins/aimi-contracts` ; `replay(engine, captures)` dans `plugins/aimi-testkit` : séquentiel, déterministe, chaînage d'état par `nextState` produit (l'état enregistré des ticks suivants est ignoré) ; comparateur `compare(expected, actual)` : epsilon double `AimiReplayDoubleEpsilon = 1e-9`, compare commande, `nextState.generation`, événements d'entraînement/persistance, `telemetry.reasonCode`, `safety.holdReasonCode`, commande appariée ; le texte de trace n'est **pas** comparé ; `renderReport` produit le rapport PASS/FAIL par tick | `plugins/aimi-contracts/src/commonMain/kotlin/app/aaps/plugins/aimicontracts/AimiTickCapture.kt` ; `plugins/aimi-testkit/src/commonMain/kotlin/app/aaps/plugins/aimitestkit/AimiReplayRunner.kt`, `AimiReplayComparator.kt`, `AimiReplayReport.kt` |
| Moteur différentiel (`comparison`) | Le package **existe** : `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/comparison/`, 8 fichiers. `VirtualGlucoseEngine.calculateNextBg(realBg, lastSimBg, realActivity, simActivity, isf, tickMinutes = 5,0)` : `impact = −(activitéSim − activitéRéelle) × ISF`, déviation cumulée plafonnée à **±150 mg/dL**, BG simulée plancher **39 mg/dL**. La classe `DualEngineSimulator` existe mais vit dans le fichier `AimiSmbSimulator.kt` ; elle fait tourner AIMI contre OpenAPS SMB (pas baseline contre candidat) et n'utilise le BG virtuel que pour le bras SMB, via `VirtualInsulinReservoir` / `VirtualIobCalculator` (pic d'insuline codé 75 min, DIA du profil, projection IOB 4 h). `AimiSmbComparator.kt` est le comparateur live équivalent (réservoir élagué à 6 h) | `…/comparison/VirtualGlucoseEngine.kt`, `…/comparison/AimiSmbSimulator.kt`, `…/comparison/VirtualSmbState.kt`, `…/comparison/AimiSmbComparator.kt` |
| KPI / score (`comparison`) | `KpiCalculator` (objet) : `calculate(algo, decisions, bgReadings, periodStart, periodEnd) → AlgorithmKpi` avec `tir70_180`, `tir70_140`, `timeBelow70`, `timeBelow54`, `timeAbove180`, `timeAbove250`, moyenne/médiane/écart-type/CV/GMI, `tdd`, `basalTotal`, `smbTotal`, événements hypo (< 70), hypo sévère (< 54), hyper (> 250 pendant > 30 min) ; les temps sont des **% de lectures**. `PerformanceScorer` (objet) : score composite 0–10, pondérations BALANCED sécurité 0,50 / contrôle 0,30 / régularité 0,20 ; pénalités −1,0 par hypo, −2,5 par hypo sévère, etc. ; vainqueur si écart > 0,3 | `…/comparison/KpiCalculator.kt`, `…/comparison/PerformanceScorer.kt`, `…/comparison/ComparisonData.kt` |
| Audit d'origine | `InsulinOriginMeter` : fenêtre temporelle **7 jours** (`DEFAULT_WINDOW_MS = 7 × 24 × 60 × 60 × 1000`), cap mémoire `DEFAULT_MAX_SAMPLES = 20 160` ; règle d'attribution `raw = max(modelOutputU, autodriveFloorU)`, part plancher `finalU × (raw − model) / raw`, reste au modèle, les deux à zéro → `otherOriginU` ; seuil « modèle zéro » `0,01 U` ; sorties `modelOriginShare`, `floorOriginShare` (ratios **pondérés par tick**, insensibles à la cadence ; les totaux en U sont pondérés par tick et ne sont **pas** des unités délivrées) ; **strictement passif** (rien dans la chaîne de dose ne le lit), **en mémoire seule** (redémarrage = fenêtre vide), **aucun seuil d'alerte ni d'action dans le code** | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/quality/InsulinOriginMeter.kt` |

## 0.1 Définitions utilisées partout dans cette spec

- **Baseline** `B(t)` : dose SMB décidée au tick `t` par le moteur déterministe AIMI, sans aucun ajustement ML (U).
- **Résidu brut** `r(t)` : sortie du modèle candidat pour le tick `t`, avant clamp (U).
- **Ajustement** `a(t) = clamp(r(t), cap(t))`, avec `cap(t) = min(capU_palier ; capPct_palier × B(t))`. Au palier initial : `capU = 0,05 U`, `capPct = 25 %`. Si `B(t) = 0`, alors `cap(t) = 0` et `a(t) = 0` : le ML ne crée jamais une dose là où la baseline n'en demande pas.
- **Composition** `C(t) = B(t) + a(t)` : ce que le candidat aurait délivré (shadow) ou délivre (actif).
- **Délivré réel** `D(t)` : le label du tick `t`, champ `labelSmbU` de la table d'échantillons (SPEC 1), lu avec sa sémantique `labelKind` (décidé ou délivré selon la ligne, jamais mélangés dans une même évaluation).
- **Évidence des portes (normatif — revue du 19 nov. 2026, point 3)** : les étapes 1 à 6 de ce protocole ne s'évaluent de façon **contraignante** que sur des lignes natives à baseline exécuteur (`baselineFormulaVersion = EXECUTOR_V1`). Sur des lignes reconstruites (baseline proxy `PROXY_FORMULA_V1`), les mêmes calculs peuvent être produits à titre de **criblage**, consignés au registre avec `evidenceKind = PROXY`, mais ils ne satisfont aucune porte : la composition y est calculée contre une formule sans plafond ni intervalle, et le véto hypo s'y déclencherait à cause de l'écart formule/exécuteur, pas à cause du modèle.
- **Label de composition** : l'erreur d'un candidat se mesure toujours sur `C(t)` contre `D(t)`, jamais sur le résidu seul. C'est la métrique du cadre arrêté pour la promotion, et elle s'applique dès le premier modèle (§1, étape 1).
- **Held-out canonique SPEC 4** : les **7 derniers jours complets** (168 h) précédant le lancement de l'entraînement du candidat, **exclus** de son entraînement. Distinct du split interne d'entraînement (SPEC 2 ; dans la couche absorbée : `splitInBlocks`, blocs de 12, tout 5ᵉ bloc en validation, ou 80/20 chronologique), qui ne sert qu'à l'arrêt précoce et ne produit **aucune** métrique de porte. Un tick ne peut pas être à la fois dans l'entraînement du candidat et dans son held-out canonique ; en cas de chevauchement détecté, le candidat est `REJECTED` avec le code `HELDOUT_CONTAMINATED`.
- **Tick éligible** : tick journalisé (SPEC 2) dont les features cœur (SPEC 1) sont complètes et finies, dont `B(t)` et `D(t)` sont connus. Seuls les ticks éligibles comptent dans tous les seuils en nombre de ticks de cette spec.
- **Épisode hypo** : suite de lectures CGM consécutives `< 70 mg/dL` (resp. `< 54`), au sens de `KpiCalculator.calculateSafetyEvents` (entrée dans la zone = 1 événement).

---

# (a) §1. Protocole de validation — ordre d'exécution obligatoire

Les étapes s'exécutent **dans l'ordre 1 → 6**, sans réordonnancement. Une étape en échec arrête le protocole : les étapes suivantes ne sont pas exécutées, le candidat passe à l'état `REJECTED` (ou `QUARANTINED` si l'échec est un défaut d'artefact, §2.2), la raison est écrite au registre (§2) avec le code fermé correspondant, et **rien n'est publié** : ne rien publier est l'issue sûre normale, comme dans `NeuralModelTrainer.trainAndPublish`. Aucune étape ne peut être « rattrapée » par une bonne performance à une autre étape ; les vétos (étapes 3 et 4) ne se compensent pas en moyenne.

Applicabilité : **P** = premier modèle (bootstrap B1 et premier candidat de la voie lente), **S** = candidats suivants (promotion hebdomadaire), **P+S** = les deux.

| Étape | P | S |
|---|---|---|
| 1. Portes statistiques held-out | oui, variante constante | oui, variante champion |
| 2. Probes de vivacité | oui | oui |
| 3. Véto hypo rétrospectif + (en shadow) live | oui | oui |
| 4. Rejeu différentiel | oui | oui |
| 5. Rejeu de décision (parité d'intégration) | oui, sur captures synthétiques d'intégration (§1.5) | oui, sur captures shadow réelles |
| 6. Couverture par contexte | oui | oui |

## Étape 1 — Portes statistiques sur held-out canonique

**Entrée** : candidat entraîné (SPEC 2), fenêtre d'entraînement déclarée, held-out canonique (§0.1) avec pour chaque tick éligible : features, `B(t)`, `D(t)`, `r(t)`.

**Garde de volume (précondition, échec = `REJECTED` / `HELDOUT_TOO_SMALL`)** : held-out ≥ **1 500 ticks éligibles** et ≥ **150 ticks à `D(t) > 0`**. En dessous, aucune métrique de cette étape n'est recevable.

**Calcul exact — métrique primaire (tranchée)** : **MAE de la composition**.

```
MAE_comp(candidat)  = moyenne sur le held-out de |C(t) − D(t)|
constante_MAE       = médiane des D(t) d'ENTRAÎNEMENT (meilleure constante sous MAE)
MAE_const           = moyenne sur le held-out de |constante_MAE − D(t)|
ratio_MAE           = MAE_comp / MAE_const
```

Choix justifié par l'arbre : c'est la forme `heldOutMaeAgainstConstant` / `MAE_VS_MEDIAN` de `NeuralModelTrainer`, et c'est la métrique de composition imposée par le cadre arrêté pour la promotion ; une seule métrique primaire sert donc du premier modèle au dernier. Le piège documenté dans le code absorbé — MAE sur un label épars contre sa médiane nulle — ne s'applique pas ici parce que l'erreur porte sur la **composition** (qui contient la baseline, non éparse), pas sur le résidu seul. Il est interdit de calculer cette porte sur le résidu seul.

**Calcul exact — garde-fou secondaire (repris de la tête SMB absorbée)** : **RMSE de la composition** contre la moyenne d'entraînement, forme `heldOutRmseAgainstMean` / `RMSE_VS_MEAN` :

```
RMSE_comp(candidat) = sqrt(moyenne sur le held-out de (C(t) − D(t))²)
constante_RMSE      = moyenne des D(t) d'ENTRAÎNEMENT
RMSE_const          = sqrt(moyenne sur le held-out de (constante_RMSE − D(t))²)
ratio_RMSE          = RMSE_comp / RMSE_const
```

**Seuils — premier modèle (P)** : passe si et seulement si

- `MAE_const > 0` et `RMSE_const > 0` (si la meilleure constante a une erreur nulle, il n'y a rien à apprendre : échec `NOTHING_TO_LEARN`, comme le garde `baselineError <= 0` de `trainAndPublish`) ;
- `ratio_MAE ≤ 0,95` **et** `ratio_RMSE ≤ 0,95`.

Le 0,95 est la constante réelle des deux têtes absorbées (`MAX_BASELINE_MAE_RATIO`, `SMB_MAX_BASELINE_ERROR_RATIO`).

**Seuils — candidats suivants (S), porte champion/challenger du cadre arrêté** : le champion en service est évalué **sur le même held-out canonique, avec la même métrique primaire**, en rejouant ses résidus journalisés ou ré-inférés sur les mêmes ticks :

- passe si et seulement si `MAE_comp(candidat) ≤ 0,95 × MAE_comp(champion)` (marge ≥ 5 %) ;
- et garde-fou : `ratio_RMSE(candidat) ≤ 0,95` (le candidat doit toujours battre la constante en RMSE, même s'il bat le champion en MAE) ;
- si le champion est absent, mort (étape 2 appliquée au champion : échec) ou retiré pour véto, la variante « premier modèle » s'applique à la place — un champion défaillant ne peut pas bloquer un candidat, leçon de la couche absorbée (`requireIncumbentBeat` désactivé, incumbent mort supprimé).

La marge de 5 % ci-dessus est une **exigence de supériorité**, à ne pas confondre avec `valLossTolerance = 1,05` de la couche absorbée, qui est une tolérance en sens inverse (§0).

**Comptabilité des victoires** : une « victoire » = un cycle hebdomadaire où l'étape 1 (variante S) passe **et** les étapes 2 à 6 passent. La promotion exige **deux victoires consécutives** du même lignage candidat (deux candidats successifs entraînés à ≥ 7 jours d'intervalle, chacun excluant les 7 derniers jours) ; un échec à n'importe quelle étape remet le compteur à 0. Intervalle minimal entre deux promotions : **7 jours**. Le compteur vit au registre (§2, `promotion.consecutiveWins`).

**Issue** : passe → étape 2. Échec → `REJECTED`, code `GATE_MAE_RATIO` (primaire), `GATE_RMSE_RATIO` (garde-fou) ou `GATE_CHAMPION_MARGIN` (marge champion insuffisante) ; valeurs candidat, référence et seuils écrits au registre.

## Étape 2 — Probes de vivacité

**Entrée** : le candidat tel qu'il sera chargé par le runtime (artefact SPEC 3 désérialisé), le held-out canonique, les ancres cliniques `[70,0 ; 140,0 ; 250,0]` mg/dL (`BasalNeuralLearner.ClinicalBgAnchors.PROBE_BG_MGDL`).

**Calculs exacts et seuils (tous obligatoires, forme `NeuralModelTrainer.passesPublishProbes` + `heldOutPredictionSpread`)** :

1. **Finitude** : la prédiction sur l'entrée sonde (centroïde des features d'entraînement, jamais le vecteur zéro — leçon écrite dans `trainAndPublish`) et sur **100 %** des ticks held-out doit être finie. Un seul `NaN`/`Inf` = échec.
2. **Plage** : pour tout tick held-out, le résidu brut doit vérifier `r(t) ∈ [−0,50 ; +0,50] U` et la composition `C(t) ∈ [0,0 ; 5,0] U` (borne haute reprise de `SMB_OUTPUT_RANGE`). Le dépassement de plage sur la sonde centroïde seule suffit à rejeter, y compris au bootstrap (leçon G2 de `NeuralModelPublishGateTest` : la sonde de plage s'applique au premier modèle).
3. **Spread held-out ≥ 0,05 U** : `heldOutPredictionSpread` au sens du code absorbé — moyenne des ajustements `a(t)` du décile supérieur moins moyenne du décile inférieur, sur les ticks held-out (`HELD_OUT_SPREAD_FRACTION = 0,10`) — doit vérifier `spread ≥ 0,05 U` (`SMB_MIN_OUTPUT_SPREAD`). Un candidat dont l'ajustement bouge de moins que le cap initial ne peut rien changer au traitement : c'est la définition d'un modèle constant en pratique.
4. **Sonde à un axe** : en balayant la feature glycémie sur les trois ancres fixes (autres features à leur médiane d'entraînement, forme `spreadProbeVectors`), le spread des résidus bruts doit être `≥ 0,05 U`. Les fenêtres en percentiles du corpus sont interdites.

**Issue** : passe → étape 3. Échec → `REJECTED`, code `GATE_NONFINITE`, `GATE_RANGE` ou `GATE_SPREAD` selon le premier sous-test en échec (ordre 1, 2, 3, 4).

## Étape 3 — Véto hypo rétrospectif (et règle live associée)

**Règle exacte et testable — rétrospectif** : soit l'ensemble `H` des ticks éligibles de la fenêtre rétrospective définie ci-dessous tels qu'**au moins une lecture CGM `< 70 mg/dL`** survient dans l'intervalle `(t ; t + 60 min]`. Pour chaque `t ∈ H`, calculer l'excès contrefactuel :

```
excès(t) = C(t) − D(t)        (U, par tick)
```

**Véto si et seulement s'il existe `t ∈ H` avec `excès(t) > X`, avec X = 0,02 U.**

- `X = 0,02 U` est fixé par la présente spec : 40 % du cap initial (0,05 U). Tout candidat qui, sur un tick effectivement suivi d'une hypo dans l'heure, aurait ajouté plus de 0,02 U au délivré réel est refusé, quelle que soit sa performance moyenne.
- **Lignes éligibles de `H`** : lignes natives `EXECUTOR_V1` uniquement. Les lignes reconstruites sont exclues de `H` (voir « Évidence des portes ») : leur excès mesurerait l'écart entre la formule proxy et la dose réelle, pas le comportement du candidat. Pour un candidat bootstrapé sans historique natif, l'étape rétrospective est consignée `NOT_EVALUABLE_PROXY` au registre ; le véto contraignant est alors le véto live de B2, évalué sur les lignes natives du shadow.
- Fenêtre rétrospective : held-out canonique (7 j) **plus** les 21 jours d'entraînement qui le précèdent, en ré-inférant le candidat sur ces ticks (fenêtre totale 28 j). Le véto porte donc aussi sur des données vues à l'entraînement : il teste une propriété de sécurité du candidat, pas sa généralisation.
- Si `H` est vide sur 28 j (aucun tick suivi d'hypo), l'étape est **non concluante**, pas « passée par défaut » : le candidat peut poursuivre aux étapes 4 à 6 mais ne peut pas être activé ; il reste en `SHADOW` jusqu'à ce que `H` contienne ≥ **10 ticks** ou que 28 jours supplémentaires de shadow se soient écoulés avec `H` toujours vide, auquel cas l'étape est déclarée `PASS` avec la mention registre `HYPO_SET_EMPTY_28D_PLUS_SHADOW`. Cette mention est obligatoire au registre.

**Règle live (shadow, puis actif — même règle, §4)** : pendant le shadow, chaque tick journalisé est évalué a posteriori dès que l'horizon de 60 min est observable : si une lecture `< 70 mg/dL` survient dans `(t ; t + 60 min]` et `excès_shadow(t) = C_shadow(t) − D(t) > 0,02 U`, c'est **1 événement de véto**. **Exigence : véto = 0 événement** sur toute la phase shadow (B2 et voie lente phase 1). Un seul événement arrête la phase : candidat `REJECTED`, code `HYPO_VETO_LIVE`, retour à la baseline journalisante (voie lente) ou maintien du champion en service (bootstrap/promotion).

**Issue rétrospective** : passe (ou passe avec mention ci-dessus) → étape 4. Véto → `REJECTED`, code `HYPO_VETO_RETRO`, avec au registre le nombre de ticks violants, l'excès maximal et l'horodatage du pire tick.

## Étape 4 — Rejeu différentiel (non-nocivité contrefactuelle)

**Moteur imposé** : le moteur différentiel de la branche, package `comparison` — `VirtualGlucoseEngine` pour la trajectoire, `KpiCalculator` pour les métriques. **Adaptation à construire (le code existant ne le fait pas)** : `DualEngineSimulator` (fichier `AimiSmbSimulator.kt`) compare aujourd'hui AIMI à OpenAPS SMB ; la présente spec exige un mode de rejeu où le bras simulé est **« baseline + candidat »** : à chaque tick historique, l'activité d'insuline simulée est calculée à partir des décisions `C(t)` (réservoir virtuel au sens de `VirtualSmbState.kt` : `VirtualInsulinReservoir` + `VirtualIobCalculator`), l'activité réelle à partir des décisions historiques, et `VirtualGlucoseEngine.calculateNextBg` produit la BG contrefactuelle. La trajectoire réelle sert d'ancre, comme dans le code existant.

**Entrée et fenêtre** : les **7 jours du held-out canonique**, ticks de 5 min, ISF du profil historique de chaque tick. Conditions de recevabilité (sinon issue `INCONCLUSIVE` = échec de l'étape, code `DIFF_INCONCLUSIVE`) : ≥ **1 500 ticks** rejoués ; `errors` du simulateur = **0** ; part des ticks où la déviation cumulée atteint le plafond ±150 mg/dL **< 1 %** (au-delà, la trajectoire est saturée par le garde-fou du moteur et ne prouve rien).

**Métriques et seuils (calculées par `KpiCalculator.calculate` sur la BG contrefactuelle vs la BG réelle, mêmes lectures, même période)** :

| Métrique | Définition | Seuil | Nature |
|---|---|---|---|
| Δ temps en cible | `tir70_180(sim) − tir70_180(réel)`, points de % | `≥ −2,0` points | porte |
| Δ temps < 70 | `timeBelow70(sim) − timeBelow70(réel)`, points de % | `≤ 0,0` point | **VÉTO** — tolérance zéro, aucune dégradation admise, si minime soit-elle au-delà de l'arrondi de calcul (les deux valeurs sont des % de lectures sur le même dénominateur : l'égalité stricte est calculable) |
| Δ temps < 54 | `timeBelow54(sim) − timeBelow54(réel)`, points de % | `≤ 0,0` point | **VÉTO** — tolérance zéro |
| Δ insuline totale | `(tdd(sim) − tdd(réel)) / tdd(réel)` sur la fenêtre, `tdd = basalTotal + smbTotal` au sens de `KpiCalculator` ; pour la V1, le candidat n'ajustant que le SMB, `basalTotal(sim) = basalTotal(réel)` et l'écart vient du SMB | `∈ [−10 % ; +5 %]` | porte |

Le score composite `PerformanceScorer` peut être joint au rapport à titre descriptif ; il est **interdit** comme critère de porte (un score moyen masquerait exactement les dégradations hypo que les deux vétos ci-dessus existent pour interdire).

**Limites du moteur, écrites et opposables** : (i) effet insuline **linéaire en ISF** (`impact = −Δactivité × ISF`), sans saturation, sans résistance dynamique, sans modèle d'absorption des glucides propre — l'évolution naturelle est celle de la trajectoire réelle, par construction du moteur à déviation ; (ii) déviation plafonnée à ±150 mg/dL et BG plancher 39 mg/dL : les queues de distribution sont tronquées par le moteur lui-même ; (iii) IOB virtuel à pic fixe 75 min et DIA du profil (`VirtualIobCalculator`) ; (iv) validité limitée à des **horizons de quelques heures** — le réservoir du comparateur live est élagué à 6 h, la projection IOB à 4 h ; le rejeu est donc mené en segments chaînés de 6 h maximum, ré-ancrés sur la BG réelle à chaque segment, et aucun résultat au-delà de 6 h continues n'est recevable ; (v) en conséquence, **cette étape prouve la non-nocivité contrefactuelle du candidat dans les limites du modèle, pas son bénéfice maximal, pas sa sécurité prospective** : le bénéfice se constate en shadow et en actif borné, la sécurité prospective repose sur le cap, le véto live (§4) et le circuit breaker, pas sur ce rejeu.

**Issue** : passe → étape 5. Échec porte → `REJECTED`, code `DIFF_TIR_DEGRADED`, `DIFF_INSULIN_OUT_OF_BAND`. Véto → `REJECTED`, code `DIFF_VETO_BELOW70` ou `DIFF_VETO_BELOW54`. Inconcluant → `REJECTED`, code `DIFF_INCONCLUSIVE` (le candidat peut être ré-entraîné et représenté au cycle suivant).

## Étape 5 — Rejeu de décision (parité d'intégration)

**Objet** : prouver que le candidat branché dans le moteur produit **exactement** les ajustements qu'il a journalisés en shadow — c'est un test d'intégration (bon artefact, bon schéma de features, bonne normalisation, bon clamp), pas un test de qualité.

**Mécanisme imposé** : harnais `aimi-testkit` — captures `AimiTickCapture` (`plugins/aimi-contracts`), exécution `replay(engine, captures)` (chaînage d'état par `nextState`), comparaison `compare(expected, actual)` (epsilon double `1e-9`), rapport `renderReport`.

- **Candidats suivants (S)** : les captures sont celles des ticks shadow du candidat (au minimum les **800 derniers ticks shadow éligibles**, ou tous si le shadow en compte moins sans descendre sous 800 — le seuil B2, §3). Le champ « attendu » de chaque capture porte l'ajustement journalisé en shadow ; le moteur est ré-exécuté avec l'artefact candidat chargé depuis le store.
- **Premier modèle (P)** : il n'existe pas encore de shadow du candidat ; l'étape s'exécute sur un jeu de **200 captures d'intégration** construites depuis le held-out canonique (mêmes entrées que l'étape 1), dont l'« attendu » est l'ajustement calculé par le chemin d'inférence de référence de l'entraînement (SPEC 2). Elle prouve l'identité entraînement ↔ runtime avant tout shadow ; elle sera rejouée sur captures réelles en fin de B2 comme condition B2 → B3 (§3).

**Seuil** : **100 % des ticks `passed`**, zéro diff sur la commande (pour la V1 : le champ porteur de l'ajustement SMB), zéro diff sur `nextState.generation`, les événements et les codes de raison comparés par le comparateur existant. Un seul tick en échec = échec de l'étape.

**Issue** : passe → étape 6. Échec → code `REPLAY_PARITY_FAIL` ; si l'échec vient d'un artefact illisible, d'un hash incohérent ou d'un schéma incompatible : `QUARANTINED` (§2.2) au lieu de `REJECTED`, car le défaut est dans l'artefact, pas dans l'apprentissage.

## Étape 6 — Couverture par contexte (condition d'activation restreinte)

**Entrée** : le rapport de couverture par contexte de la SPEC 1, calculé sur la fenêtre d'entraînement + held-out du candidat, pour chaque contexte déclaré par la SPEC 1. La présente spec ne redéfinit ni les contextes ni leurs détecteurs ; elle fixe les classes de couverture et leurs conséquences.

**Classes (par contexte, seuils chiffrés)** :

| Classe | Condition (ticks éligibles du contexte) |
|---|---|
| `COUVERT` | ≥ **200** ticks **et** ≥ **30** ticks à label non nul (`D(t) > 0`) |
| `PAUVRE` | 50–199 ticks, ou 10–29 ticks à label non nul (et non `COUVERT`) |
| `ABSENT` | < **50** ticks, ou < **10** ticks à label non nul |

**Conséquence tranchée — activation restreinte, appliquée dans la composition à chaque tick** : le candidat n'est jamais activé « sans restriction ». Le cap effectif est modulé par la classe du contexte du tick courant :

```
facteurContexte = 1,0 si COUVERT ; 0,5 si PAUVRE ; 0,0 si ABSENT
cap(t) = min(capU_palier × facteurContexte ; capPct_palier × facteurContexte × B(t))
```

- Contexte `ABSENT` : ajustement forcé à **0** — baseline pure pour ce tick. Le modèle n'a aucune donnée sur ce contexte ; il n'y dose pas.
- Contexte `PAUVRE` : cap **divisé par deux** (au palier initial : `min(0,025 U ; 12,5 % × B(t))`).
- La classe utilisée à chaque tick est journalisée avec la décision (SPEC 2), de sorte que l'audit (§4) peut distinguer « le modèle n'a rien proposé » de « la couverture a coupé l'ajustement ».
- Si **tous** les contextes déclarés sont `ABSENT`, le candidat ne peut pas être activé du tout : échec de l'étape, code `COVERAGE_ALL_ABSENT`. Si au moins un contexte est `COUVERT` ou `PAUVRE`, l'étape passe **avec la restriction ci-dessus**, qui fait partie de l'activation (elle est écrite au registre, champ `coverage`, et ne se lève que par un nouveau candidat dont le rapport de couverture re-classe le contexte — jamais par un réglage manuel).

**Issue** : passe (avec restriction) → candidat éligible à la transition demandée (§3). Échec → `REJECTED`, code `COVERAGE_ALL_ABSENT`.

---

# (b) §2. Registre des modèles

## 2.1 Forme et emplacement

- Un fichier **`model_registry.json`** situé **dans le même répertoire que les poids**, à côté des artefacts du store existant (`AimiNeuralModelStore` : cible + `.bak` + `.tmp`). Écriture par le même protocole atomique que les poids : `AimiStorage.replaceText` / `replaceKeepingBackup` (`.tmp` puis renommage) — un registre à moitié écrit ne doit jamais être lu.
- Contenu : un objet JSON `{ "registryFormatVersion": 1, "models": [ … ] }`, un enregistrement par modèle, **append-only côté historique** : on ajoute des enregistrements et on met à jour les champs d'état de l'enregistrement courant ; on ne supprime jamais un enregistrement (§2.4).
- Le registre est la source de vérité du cycle de vie. Les fichiers de poids sans enregistrement correspondant sont orphelins : au démarrage, un poids orphelin est placé `QUARANTINED` (enregistrement créé d'office, code `ORPHAN_ARTIFACT`) et n'est jamais servi.

## 2.2 Schéma JSON exact

Chaque champ : nom, type, obligatoire (**O**) ou facultatif (**F**), exemple.

| Champ | Type | O/F | Exemple | Règle |
|---|---|---|---|---|
| `modelId` | string (UUID) | O | `"3f7c2a10-…" ` | Identité unique, immuable, générée à la création du candidat |
| `modelSpecId` | string | O | `"aimi-ml-core-v1"` | Identifiant de la spécification de modèle (features/label, SPEC 1) ; V1 cœur uniquement |
| `modelVersion` | string | O | `"1.4.0"` | Version du modèle produit par l'entraînement (SPEC 2) : incrémentée à chaque candidat entraîné |
| `formatVersion` | integer | O | `3` | Version du format d'artefact (SPEC 3) ; à ne pas confondre avec `AimiNeuralNetwork.SCHEMA_VERSION = 2` historique |
| `tier` | string (enum) | O | `"CORE"` | V1 : seule valeur admise `CORE` |
| `state` | string (enum §2.3) | O | `"SHADOW"` | État courant du cycle de vie |
| `parentModelId` | string \| null | O | `"91ab…"` ou `null` | Provenance chaînée : `modelId` du champion que ce candidat cherche à remplacer ; `null` pour le premier modèle. La chaîne ne doit jamais contenir de cycle ni de référence absente |
| `trainingRunId` | string | O | `"train-2026-11-16T02-00-00Z-0042"` | Identifiant du journal d'entraînement (SPEC 2) ayant produit ce candidat |
| `datasetFingerprint` | string | O | `"sha256:9be2…"` | Empreinte du corpus d'entraînement (calcul SPEC 2) ; deux candidats de même empreinte et même `trainingRunId` sont un doublon : le second est refusé à la création |
| `trainingWindowStartMs` | integer (epoch ms) | O | `1759276800000` | Début de la fenêtre d'entraînement, held-out canonique **exclu** |
| `trainingWindowEndMs` | integer (epoch ms) | O | `1766016000000` | Fin de la fenêtre d'entraînement (= début du held-out canonique) |
| `heldOutStartMs` | integer (epoch ms) | O | `1766016000000` | Début du held-out canonique (7 derniers jours) |
| `heldOutEndMs` | integer (epoch ms) | O | `1766620800000` | Fin du held-out canonique |
| `rowCount` | integer | O | `19872` | Nombre de lignes du corpus d'entraînement (après filtres SPEC 2) |
| `heldOutRowCount` | integer | O | `2016` | Nombre de ticks éligibles du held-out canonique |
| `artifactFileName` | string | O | `"aimi_ml_core_1.4.0.bin"` | Nom du fichier d'artefact dans le répertoire des poids (SPEC 3) |
| `artifactSha256` | string | O | `"sha256:41cd…"` | Hash de l'artefact tel qu'écrit ; revérifié à chaque chargement ; incohérence → `QUARANTINED` |
| `artifactSizeBytes` | integer | O | `48213` | Taille de l'artefact |
| `gates` | array d'objets (schéma ci-dessous) | O | voir exemple | Un objet **par porte exécutée**, dans l'ordre §1 ; une porte non exécutée parce qu'une précédente a échoué est **absente** du tableau, jamais marquée « passée » |
| `coverage` | objet | O | voir exemple | Par contexte SPEC 1 : `{ "ticks": int, "nonZeroLabelTicks": int, "class": "COUVERT"\|"PAUVRE"\|"ABSENT" }` |
| `promotion` | objet | O | voir exemple | `{ "consecutiveWins": int, "lastPromotionMs": int\|null, "championModelIdAtEval": string\|null }` |
| `capRamp` | objet | O | voir exemple | `{ "stage": int, "capU": number, "capPct": number, "stageSinceMs": int, "ceilingCapU": 0.15, "ceilingCapPct": 0.50 }` (§3, rampe) |
| `trainingCorpusKind` | texte | O | `"PROXY"` | Couple d'entraînement du candidat : `PROXY` (run bootstrap `DECIDED`/`PROXY_FORMULA_V1`) ou `NATIVE` (run `PRE_CAP`/`EXECUTOR_V1`) |
| `promotionEligible` | booléen | O | `false` | `false` pour tout candidat `PROXY` (choix (a), revue du 19 nov. 2026) : criblage et shadow d'observation uniquement, transition `SHADOW → ACTIVE` interdite ; `true` seulement pour un candidat entraîné sur un run 100 % natif |
| `decisionCode` | string (enum §2.5) | O | `"PROMOTED"` | Code de raison de la **dernière** décision de cycle de vie |
| `decisionBy` | string (enum) | O | `"AUTO"` | `AUTO` (portes), `USER` (manuel), `VETO` (véto/rollback automatique) |
| `decisionDetail` | string | F | `"ratio_MAE 0.88 vs seuil 0.95"` | Texte libre court, **jamais** utilisé par le code : seul `decisionCode` fait foi |
| `createdAtMs` | integer (epoch ms) | O | `1766620900000` | Création du candidat |
| `shadowStartedAtMs` | integer \| null | O | `1766621000000` | Entrée en `SHADOW` ; `null` tant qu'elle n'a pas eu lieu |
| `activatedAtMs` | integer \| null | O | `1767225800000` | Entrée en `ACTIVE` ; `null` tant qu'elle n'a pas eu lieu |
| `retiredAtMs` | integer \| null | O | `null` | Entrée en `RETIRED` / `REJECTED` / éviction de l'anneau ; `null` sinon |
| `artifactDeletedAtMs` | integer \| null | O | `null` | Suppression physique des poids (éviction d'anneau ou quarantaine purgée) ; l'enregistrement survit |
| `inRing` | boolean | O | `true` | Appartenance à l'anneau de rétention N = 3 (§2.4) |

Objet `gates[]` — schéma exact :

| Champ | Type | O/F | Exemple |
|---|---|---|---|
| `gateId` | string (enum) | O | `"STAT_MAE"` — valeurs fermées : `STAT_MAE`, `STAT_RMSE`, `STAT_CHAMPION`, `PROBE_FINITE`, `PROBE_RANGE`, `PROBE_SPREAD_HELDOUT`, `PROBE_SPREAD_AXIS`, `HYPO_VETO_RETRO`, `DIFF_TIR`, `DIFF_VETO_BELOW70`, `DIFF_VETO_BELOW54`, `DIFF_INSULIN`, `REPLAY_PARITY`, `COVERAGE` |
| `candidateValue` | number \| null | O | `0.0412` (MAE en U ; spread en U ; Δ en points de % ; comptage pour les vétos) |
| `referenceValue` | number \| null | O | `0.0468` (constante ou champion, même unité ; `null` pour les portes sans référence, ex. finitude) |
| `threshold` | number | O | `0.95` (ratio), `0.05` (spread, U), `0.0` (véto), `1.0` (parité, fraction de ticks passés) |
| `verdict` | string (enum) | O | `"PASS"` \| `"FAIL"` \| `"VETO"` \| `"INCONCLUSIVE"` |

Exemple d'enregistrement complet (valeurs fictives, structure normative) :

```json
{
  "modelId": "3f7c2a10-9b1e-4c2d-8a01-0123456789ab",
  "modelSpecId": "aimi-ml-core-v1",
  "modelVersion": "1.4.0",
  "formatVersion": 3,
  "tier": "CORE",
  "state": "SHADOW",
  "parentModelId": "91ab0000-1111-4222-8333-0123456789ab",
  "trainingRunId": "train-2026-11-16T02-00-00Z-0042",
  "datasetFingerprint": "sha256:9be2000000000000000000000000000000000000000000000000000000000000",
  "trainingWindowStartMs": 1759276800000,
  "trainingWindowEndMs": 1766016000000,
  "heldOutStartMs": 1766016000000,
  "heldOutEndMs": 1766620800000,
  "rowCount": 19872,
  "heldOutRowCount": 2016,
  "artifactFileName": "aimi_ml_core_1.4.0.bin",
  "artifactSha256": "sha256:41cd000000000000000000000000000000000000000000000000000000000000",
  "artifactSizeBytes": 48213,
  "gates": [
    { "gateId": "STAT_MAE", "candidateValue": 0.0412, "referenceValue": 0.0468, "threshold": 0.95, "verdict": "PASS" },
    { "gateId": "STAT_RMSE", "candidateValue": 0.0610, "referenceValue": 0.0661, "threshold": 0.95, "verdict": "PASS" },
    { "gateId": "STAT_CHAMPION", "candidateValue": 0.0412, "referenceValue": 0.0440, "threshold": 0.95, "verdict": "PASS" },
    { "gateId": "PROBE_SPREAD_HELDOUT", "candidateValue": 0.083, "referenceValue": null, "threshold": 0.05, "verdict": "PASS" },
    { "gateId": "HYPO_VETO_RETRO", "candidateValue": 0, "referenceValue": null, "threshold": 0, "verdict": "PASS" },
    { "gateId": "DIFF_VETO_BELOW70", "candidateValue": 0.0, "referenceValue": 0.4, "threshold": 0.0, "verdict": "PASS" },
    { "gateId": "REPLAY_PARITY", "candidateValue": 1.0, "referenceValue": null, "threshold": 1.0, "verdict": "PASS" },
    { "gateId": "COVERAGE", "candidateValue": null, "referenceValue": null, "threshold": 0, "verdict": "PASS" }
  ],
  "coverage": {
    "contextes_SPEC1": { "ticks": 4200, "nonZeroLabelTicks": 610, "class": "COUVERT" }
  },
  "promotion": { "consecutiveWins": 1, "lastPromotionMs": null, "championModelIdAtEval": "91ab0000-1111-4222-8333-0123456789ab" },
  "capRamp": { "stage": 0, "capU": 0.05, "capPct": 0.25, "stageSinceMs": 1766621000000, "ceilingCapU": 0.15, "ceilingCapPct": 0.50 },
  "decisionCode": "SHADOW_STARTED",
  "decisionBy": "AUTO",
  "decisionDetail": "Portes 1-6 passees, shadow ouvert",
  "createdAtMs": 1766620900000,
  "shadowStartedAtMs": 1766621000000,
  "activatedAtMs": null,
  "retiredAtMs": null,
  "artifactDeletedAtMs": null,
  "inRing": false
}
```

(Les clés de `coverage` sont les identifiants de contexte de la SPEC 1 ; l'exemple en montre une, nommée à titre d'illustration, sans la définir.)

## 2.3 États du cycle de vie et machine à transitions

**Liste fermée des états** : `CANDIDATE`, `SHADOW`, `ACTIVE`, `RETIRED`, `REJECTED`, `QUARANTINED`.

- `CANDIDATE` : entraîné, protocole §1 en cours ou en attente. Ne dose jamais, n'infère qu'en évaluation de portes.
- `SHADOW` : infère à chaque tick et journalise ses ajustements, sans aucun effet sur la dose délivrée.
- `ACTIVE` : seul état qui dose (dans le cap et la restriction de couverture). **Au plus un modèle `ACTIVE` à la fois**, invariant vérifié à chaque transition et à chaque démarrage.
- `RETIRED` : anciennement `ACTIVE`, remplacé ou retiré proprement ; éligible au rollback tant qu'il est dans l'anneau.
- `REJECTED` : a échoué au protocole §1 ou à une porte d'activation §3. Terminal pour cet artefact : il ne peut ni entrer en shadow, ni être activé, ni servir de cible de rollback. Un ré-entraînement produit un **nouveau** `modelId`.
- `QUARANTINED` : **justifié et distinct de `REJECTED`** — le défaut est dans l'artefact ou son intégrité, pas dans l'apprentissage : hash `artifactSha256` incohérent, artefact illisible / schéma incompatible (étape 5), poids orphelin sans registre, sortie non finie constatée en production sur un modèle `ACTIVE`. Un modèle en quarantaine n'est jamais servi, n'occupe pas l'anneau, ne peut pas être réactivé automatiquement ; il n'en sort que par décision **manuelle utilisateur** après inspection, vers `REJECTED` (purge) — jamais directement vers `SHADOW` ou `ACTIVE`.

**Transitions (déclencheur, gardes)** :

| De → Vers | Déclencheur | Gardes (toutes requises) |
|---|---|---|
| — → `CANDIDATE` | Automatique : fin d'un entraînement (SPEC 2) | Artefact écrit par publication atomique ; `datasetFingerprint` non dupliqué ; enregistrement registre créé |
| `CANDIDATE` → `SHADOW` | Automatique par les portes | Étapes 1, 2, 3 (rétro), 4, 6 du §1 passées ; étape 5 variante applicable passée ; conditions de la transition de phase demandée (§3) réunies |
| `CANDIDATE` → `REJECTED` | Automatique par les portes | Échec d'une étape §1 (code correspondant) ou contamination du held-out |
| `CANDIDATE` → `QUARANTINED` | Automatique (intégrité) | Échec d'intégrité à l'étape 5 ou hash incohérent |
| `SHADOW` → `ACTIVE` | Automatique par les portes de phase (§3) ; **premier palier de rampe et dernier palier : validation manuelle utilisateur en plus** (§3) | Conditions §3 de la transition (B2 → B3 ou voie lente 1 → 2) toutes réunies ; **`promotionEligible = true`** (candidat entraîné sur run natif — un candidat bootstrap ne franchit jamais cette transition, choix (a)) ; étape 5 rejouée sur captures shadow réelles passée à 100 % ; aucun autre modèle `ACTIVE` (l'ancien passe `RETIRED` dans la même transaction) ; intervalle depuis la dernière promotion ≥ 7 j (candidats suivants) |
| `SHADOW` → `REJECTED` | Automatique : véto live | ≥ 1 événement de véto hypo live (§1 étape 3) pendant le shadow, ou échec de l'étape 5 sur captures réelles |
| `SHADOW` → `QUARANTINED` | Automatique (intégrité) | Sortie non finie ou hash incohérent constaté pendant le shadow |
| `ACTIVE` → `RETIRED` | Automatique : promotion d'un successeur ; ou manuel utilisateur (écran d'état, SPEC 5) ; ou automatique : rétrogradation §4 | Successeur déjà `ACTIVE` dans la même transaction (promotion), ou retour baseline / rollback exécuté (retrait) |
| `ACTIVE` → `QUARANTINED` | Automatique (intégrité) | Sortie non finie en production, hash incohérent au rechargement, part d'origine inexpliquée au-delà du seuil §4 |
| `RETIRED` → `ACTIVE` | Rollback (manuel ou automatique, §2.5/§4) | Modèle encore dans l'anneau (`inRing = true`, poids présents) ; hash revérifié ; le modèle sortant passe `RETIRED` ; effet au prochain tick (§2.5) |
| `RETIRED` → (poids supprimés, état inchangé) | Automatique : éviction d'anneau (§2.4) | `inRing` passe à `false`, `artifactDeletedAtMs` écrit ; l'état reste `RETIRED` à titre d'historique |
| `QUARANTINED` → `REJECTED` | Manuel utilisateur uniquement | Inspection tracée au registre (`decisionBy = USER`) ; poids supprimés |
| Toute autre transition | — | **Interdite.** Notamment : `REJECTED` → quoi que ce soit ; `RETIRED` → `SHADOW` ; activation simultanée de deux modèles ; saut de `CANDIDATE` à `ACTIVE` sans `SHADOW` (hors aucun cas : même le bootstrap passe par B2 shadow) |

## 2.4 Anneau de rétention N = 3

- **Occupent l'anneau** : exactement les modèles ayant été `ACTIVE` et dont les poids sont conservés pour rollback : le modèle `ACTIVE` courant + les `RETIRED` les plus récents, **3 au total au maximum**.
- N'occupent **jamais** l'anneau : `CANDIDATE`, `SHADOW` (leurs poids vivent hors anneau, un seul candidat + un seul shadow à la fois ; un nouveau candidat remplace l'ancien non promu, dont les poids sont supprimés après écriture du registre), `REJECTED`, `QUARANTINED`.
- **Règle d'éviction** : quand une promotion fait entrer un 4ᵉ modèle dans l'anneau, le **plus ancien non-actif** (plus petit `activatedAtMs` parmi les `RETIRED` de l'anneau) est évincé : poids supprimés, `inRing = false`, `artifactDeletedAtMs` écrit. Le modèle `ACTIVE` n'est jamais évincé. Le `.bak` du store (§0) est un mécanisme de sécurité anti-crash **interne à un artefact**, sans rapport avec l'anneau : l'anneau compte des modèles, pas des fichiers de sauvegarde.
- **Conservé au-delà de l'anneau** : l'enregistrement registre complet (métriques de portes, couverture, décisions, horodatages) est conservé **indéfiniment** ; seuls les **poids** sont supprimés. Un modèle évincé ne peut plus servir de cible de rollback (ses poids n'existent plus) — l'écran d'état (SPEC 5) doit l'afficher comme « historique, non restaurable ».

## 2.5 Retour arrière (rollback)

**Déclencheurs manuels** : bouton de l'écran d'état (SPEC 5) « Revenir au modèle précédent » (cible : le `RETIRED` le plus récent de l'anneau) et bouton « Désactiver le ML » (cible : baseline pure). Aucune confirmation par les portes n'est exigée pour un rollback manuel : revenir en arrière est toujours permis.

**Déclencheurs automatiques** : véto en réel et dégradations d'audit, avec la correspondance déclencheur → action fixée au §4.3 (palier de cap, modèle précédent, ou baseline pure selon le cas). Un rollback automatique écrit `decisionBy = VETO` et le code correspondant (§2.6).

**Délai d'effet** : **au prochain tick** de la boucle. Aucun changement en cours de tick ; aucune dose déjà décidée n'est rappelée ni modifiée. Le pointeur « modèle actif » bascule atomiquement entre deux ticks, et le premier tick sous le modèle restauré journalise le `modelId` restauré.

**Effet sur la table d'échantillons — règle écrite** : **rien n'est réécrit.** Chaque ligne de la table (SPEC 2) garde définitivement l'identité du modèle qui était actif (ou en shadow) au moment de sa décision (`modelId`, palier de cap, classe de couverture). Un rollback ne modifie que les lignes **futures**. Il est interdit de re-étiqueter rétrospectivement des lignes au nom du modèle restauré : l'entraînement et les held-out futurs dépendent de cette provenance exacte, et la réécrire fausserait à la fois l'audit d'origine (§4) et la porte champion/challenger (§1).

## 2.6 Codes de raison — liste fermée (`decisionCode`)

Toute valeur hors de cette liste est un défaut d'implémentation ; le registre refuse une écriture avec un code inconnu.

`CREATED`, `SHADOW_STARTED`, `PROMOTED`, `ACTIVATED_MANUAL`, `SUPERSEDED`, `GATE_MAE_RATIO`, `GATE_RMSE_RATIO`, `GATE_CHAMPION_MARGIN`, `NOTHING_TO_LEARN`, `HELDOUT_TOO_SMALL`, `HELDOUT_CONTAMINATED`, `GATE_NONFINITE`, `GATE_RANGE`, `GATE_SPREAD`, `HYPO_VETO_RETRO`, `HYPO_VETO_LIVE`, `DIFF_TIR_DEGRADED`, `DIFF_VETO_BELOW70`, `DIFF_VETO_BELOW54`, `DIFF_INSULIN_OUT_OF_BAND`, `DIFF_INCONCLUSIVE`, `REPLAY_PARITY_FAIL`, `COVERAGE_ALL_ABSENT`, `RAMP_STAGE_UP`, `RAMP_STAGE_DOWN_VETO`, `ROLLBACK_MANUAL`, `ROLLBACK_VETO`, `ROLLBACK_AUDIT`, `ROLLBACK_BREAKER`, `BASELINE_ONLY_MANUAL`, `BASELINE_ONLY_AUDIT`, `QUARANTINE_HASH`, `QUARANTINE_NONFINITE_PROD`, `QUARANTINE_ORIGIN`, `ORPHAN_ARTIFACT`, `RING_EVICTED`, `RETIRED_MANUAL`.

---

# (c) §3. Porte d'activation — tableau récapitulatif unique

Ce tableau est la **seule** référence normative des transitions de phase. Toutes les conditions d'une ligne sont cumulatives (ET logique), sauf mention contraire. « Véto » désigne la règle du §1 étape 3 (excès > 0,02 U sur un tick suivi d'une hypo < 70 dans l'heure). Les critères du cadre arrêté y sont consolidés tels quels ; les lignes marquées « (complété) » sont les ajouts de la présente spec, nécessaires pour qu'aucune transition ne repose sur un trou.

| Transition | Critère | Seuil exact | Vérification | Échec → conséquence |
|---|---|---|---|---|
| **B1 → B2** (validation rétrospective → shadow raccourci) | Étapes §1 n° 1 à 6 | Toutes passées, dans l'ordre — sur évidence native si elle existe ; sur évidence **proxy** (bootstrap), elles valent **criblage d'admission au shadow** (`evidenceKind = PROXY` au registre), pas validation : la promotion reste interdite tant que les portes contraignantes n'ont pas été repassées sur lignes natives en B2 | Protocole §1 sur held-out canonique | Pas de shadow ; candidat `REJECTED` (code de l'étape) ; B1 peut ré-entraîner |
| B1 → B2 | Volume held-out | ≥ 1 500 ticks éligibles, ≥ 150 à `D(t) > 0` | Étape 1, garde de volume | `REJECTED` / `HELDOUT_TOO_SMALL` |
| B1 → B2 | Registre complet | Enregistrement §2 créé, `gates[]` renseigné, hash d'artefact vérifié | Chargement depuis le store | `QUARANTINED` si intégrité en cause, sinon blocage sans état |
| B1 → B2 (complété) | Véto hypo rétrospectif | 0 tick violant sur 28 j (ou mention `HYPO_SET_EMPTY…` du §1) — **sur lignes natives `EXECUTOR_V1`** ; si aucune ligne native (bootstrap pur) : `NOT_EVALUABLE_PROXY`, le véto contraignant est le véto live de B2 | Étape 3 | `REJECTED` / `HYPO_VETO_RETRO` |
| **B2 → B3** (shadow raccourci → actif borné) | Durée live du shadow | **≥ 3 jours ET ≥ 1 500 ticks natifs éligibles** pour le held-out de l'étape 1 — à ~288 ticks/jour, 3 jours ne donnent que ~860 ticks : **en pratique, le shadow dure au moins ~6 jours** ; la condition de volume est la condition réelle, les 3 jours n'en sont que le plancher calendaire | `shadowStartedAtMs` du registre + journal shadow | Shadow prolongé, pas d'activation |
| B2 → B3 | Ticks journalisés en shadow | **≥ 800 ticks** éligibles | Journal shadow (SPEC 2) | Shadow prolongé |
| B2 → B3 | Véto hypo live | **= 0 événement** | Règle live §1 étape 3, horizon 60 min échu pour chaque tick compté | Candidat `REJECTED` / `HYPO_VETO_LIVE` ; retour B1 |
| B2 → B3 | Accord candidat / baseline | **p99 de \|`a(t)`\| proposé ≤ cap initial (0,05 U)** | Percentile 99 des ajustements journalisés en shadow | Shadow prolongé + alerte ; si p99 > cap : défaut de clamp, candidat `QUARANTINED` (le clamp journalisé ne peut pas dépasser le cap : un dépassement prouve un défaut d'intégration, pas un modèle agressif) |
| B2 → B3 (complété) | Saturation du cap en shadow | ≤ **5 %** des ticks avec \|`a(t)`\| = cap exactement | Journal shadow | Shadow prolongé ; saturation persistante 2 × 3 j → candidat `REJECTED` / `GATE_SPREAD` (modèle qui ne vit qu'au cap) |
| B2 → B3 (complété) | Rejeu de décision sur captures réelles | 100 % des ticks passés, 0 diff | Étape 5 sur ≥ 800 captures shadow | `REJECTED` / `REPLAY_PARITY_FAIL` ou `QUARANTINED` (intégrité) |
| B2 → B3 (complété) | Validation manuelle | Utilisateur valide l'activation du **premier** modèle dans l'écran d'état (SPEC 5) | Registre : `decisionBy = USER` | Activation en attente, shadow continue (plafond 14 j, puis retour B1) |
| **Voie lente 0 → 1** (baseline journalisante → shadow) | Durée de journalisation baseline | **≥ 7 jours** | Journal (SPEC 2), horodatages | Phase 0 prolongée |
| Voie lente 0 → 1 | Lignes journalisées | **≥ 2 000 lignes** éligibles | Table d'échantillons (SPEC 2) | Phase 0 prolongée |
| Voie lente 0 → 1 | Ticks à label non nul | **≥ 50**, dont **≥ 15 hors repas déclaré** | Table d'échantillons + drapeau repas (SPEC 1) | Phase 0 prolongée |
| Voie lente 0 → 1 (complété) | Premier candidat entraîné et portes rétrospectives | Étapes §1 n° 1, 2, 3 (rétro), 4, 6 passées (étape 5 variante premier modèle) | Protocole §1 adapté : held-out = 7 derniers jours de la phase 0 | Reste en phase 0 journalisante ; nouvel entraînement après + 200 lignes ou + 24 h (cadence reprise de `AimiSmbTrainingSchedule` : intervalle 6 h, 200 lignes, stale 24 h) |
| **Voie lente 1 → 2** (shadow → actif) | Durée du shadow | **≥ 14 jours** | `shadowStartedAtMs` | Shadow prolongé |
| Voie lente 1 → 2 | Prédictions shadow | **≥ 4 000 prédictions** journalisées | Journal shadow | Shadow prolongé |
| Voie lente 1 → 2 | Candidats consécutifs passant les portes | **2 candidats consécutifs** (entraînés à ≥ 7 j d'intervalle) passant les étapes §1 n° 1 à 6 | Registre : `promotion.consecutiveWins = 2` | Compteur remis à 0 au premier échec ; shadow continue |
| Voie lente 1 → 2 | Véto hypo live | **= 0 événement** sur toute la phase 1 | Règle live §1 étape 3 | Candidat courant `REJECTED` / `HYPO_VETO_LIVE` ; retour phase 0 |
| Voie lente 1 → 2 (complété) | Validation manuelle | Utilisateur valide la première activation (SPEC 5) | Registre : `decisionBy = USER` | Activation en attente |
| **B3 — rampe, palier n → n+1** | Paliers définis (cap effectif avant facteur de couverture §1 étape 6) | Palier 0 : `min(0,05 U ; 25 %)` → palier 1 : `min(0,075 U ; 37,5 %)` → palier 2 : `min(0,1125 U ; 50 %)` → palier 3 = **plafond** : `min(0,15 U ; 50 %)`. Facteur d'élargissement : **× 1,5 sur le terme en U** par palier (0,05 → 0,075 → 0,1125 → 0,15 valeur plafond, non × 1,5), **+ 12,5 points sur le terme en %**, plafonné à 50 % | Constantes de la présente spec, écrites au registre (`capRamp`) | — |
| B3 — rampe | Plafond de rampe : autorité | Le plafond (0,15 U ; 50 %) est fixé **par la présente spec** et écrit en constante de code (`MAX_RAMP_CAP_U = 0,15`, `MAX_RAMP_CAP_PCT = 0,50`) ainsi qu'au registre (`capRamp.ceilingCapU/Pct`). Il ne peut être relevé **que** par une révision écrite de la SPEC 4 **plus** une validation manuelle utilisateur ; jamais automatiquement, jamais par le modèle, jamais par un réglage de profil. **Extension montée agressive (décision de Math, 19 nov. 2026)** : le plafond général est validé, mais il ne doit pas étrangler l'ajustement quand la montée est agressive. Au palier 3 uniquement, si le contexte du tick (contextes SPEC 1) est « montée non annoncée » ou « correction d'hyper », le terme absolu du cap vaut **0,50 U** au lieu de 0,15 U (constante `MAX_RAMP_CAP_U_AGGRESSIVE_RISE = 0,50`, registre `capRamp.ceilingCapUAgressiveRise`) ; le terme relatif reste 50 %, les paliers 0 à 2 sont inchangés, et les caps de l'exécuteur (maxSMB, maxIOB, `FinalizeAndCapSmb`) s'appliquent toujours après, inchangés. **Base empirique de la valeur 0,50 U** (corpus réel de l'auteur, `oapsaimiML2_records.csv`, 11 237 lignes exploitables, 04/10–19/11/2026) : en montée agressive (delta court ≥ +2 mg/dL/5 min, BG ≥ 160 mg/dL, COB = 0 ; 654 ticks, 590 dosés), les doses SMB délivrées ont une médiane de 0,38 U (p75 : 1,09 U ; p90 : 1,60 U) et les corrections positives au-delà de la sortie modèle atteignent 0,73 U au p75 ; un terme absolu de 0,15 U aurait borné 23,5 % de ces ticks, et 0,30 U encore 19,7 %. 0,50 U est de l'ordre de la médiane des doses délivrées dans ces contextes : l'extension cesse d'être le facteur limitant sans devenir un second moteur de dose. Réserve : les corrections observées incluent la machinerie déterministe (MPC, planchers, boosts) qui relèvera de la baseline L6 et non de la tête ML ; c'est l'échelle des doses de ces contextes qui sert d'ancre, pas la correction elle-même. **À savoir** : le cap étant `min(0,50 ; 50 % × B)`, c'est le terme relatif qui borne seul tant que la baseline du tick ne dépasse pas 1 U ; les 0,50 U ne deviennent le terme actif qu'au-delà — situation fréquente en montée agressive (p75 des doses délivrées à 1,09 U), rare ailleurs : l'extension est donc ciblée de fait sur les fortes baselines, ce qui est l'intention | Revue de code + registre | Tout dépassement constaté = défaut critique : retour immédiat palier 0 + alerte |
| B3 — rampe | Ancienneté au palier courant | **≥ 7 jours** au palier, **≥ 1 500 ticks** actifs au palier | Registre (`capRamp.stageSinceMs`) + journal | Palier maintenu |
| B3 — rampe | Propreté au palier courant | **0 véto** hypo live imputable au candidat **et 0 ouverture du circuit breaker imputable au candidat** pendant les 7 jours au palier (imputable = échec d'inférence du modèle actif, ou véto dont l'excès vient de `a(t) > 0` ; les échecs d'entraînement d'un candidat non actif ne comptent pas — règle R-CB de la couche absorbée) | Journal des vétos + état du breaker (§4) | Palier maintenu ; le compteur de 7 j repart de l'événement |
| B3 — rampe | Audit au palier courant | Aucune rétrogradation §4.3 déclenchée pendant les 7 jours au palier ; taux de saturation du cap < **30 %** sur 7 j glissants | Audit §4 | Palier maintenu |
| B3 — rampe | Montée de palier : mode | Paliers 0 → 1 et 1 → 2 : **automatique** dès que les conditions ci-dessus sont réunies, avec notification. Palier 2 → 3 (plafond) : **validation manuelle utilisateur** en plus | Registre (`RAMP_STAGE_UP`, `decisionBy = AUTO` ou `USER`) | — |
| B3 — rampe | **Descente sur véto** | **Tout véto** hypo live en actif ramène **immédiatement au palier précédent** (effet au prochain tick), compteur de 7 j du nouveau palier remis à zéro | Règle §4.3 | Au palier 0, un véto ne descend plus le cap : il déclenche le rollback du §4.3 |

Après B3 au palier 0, le modèle est « actif borné » au sens du cadre arrêté ; les promotions champion/challenger ultérieures suivent le même tableau (lignes B2 → B3 pour le shadow du challenger, ramené à ≥ 3 j et ≥ 800 ticks quand un champion est déjà en service, la voie longue de 14 j / 4 000 prédictions étant réservée au premier installateur sans aucun modèle).

---

# (d) §4. Surveillance post-activation

## 4.1 Audit continu d'origine (patron `InsulinOriginMeter`)

Un compteur d'origine suit en continu, sur le patron exact de `InsulinOriginMeter` (`…/quality/InsulinOriginMeter.kt`) adapté au plugin :

- **Fenêtre** : 7 jours glissants en temps (jamais en nombre de ticks), cap mémoire 20 160 échantillons — constantes réelles du patron.
- **Attribution par tick** (adaptation déclarée : le patron oppose modèle et plancher Autodrive ; ici les trois parts sont) : `partML` = part de `D(t)` imputable à l'ajustement (`a(t)` borné par la composition), `partBaseline` = part imputable à `B(t)`, `partInexpliquée` = dose décidée alors que `B(t)` et `a(t)` sont nuls ou inconnus — jamais créditée silencieusement au ML, comme le patron crédite `otherOriginU`.
- **Sorties suivies** : `mlOriginShare`, `baselineOriginShare`, `unexplainedShare` — ratios pondérés par tick (seules valeurs lisibles en absolu ; les totaux en U pondérés par tick ne sont **pas** des unités délivrées, avertissement repris du patron), `tickCount` (témoin de fraîcheur : fenêtre vide après redémarrage, le patron est en mémoire seule), écart médian entre ticks.
- **Seuils** : le patron n'en définit **aucun** — les seuils ci-dessous sont créés par la présente spec : `unexplainedShare > 20 %` sur 7 j avec ≥ 2 000 ticks → rétrogradation §4.3 ligne A3. `mlOriginShare` seul ne déclenche **aucune** action automatique : une part ML faible peut être physiologique (baseline souvent suffisante) ; elle est journalisée et affichée, pas sanctionnée.

Le compteur reste **strictement passif** : rien dans la chaîne de dose ne le lit ; seules la rétrogradation (§4.3, processus d'audit asynchrone) et l'écran d'état (SPEC 5) consomment ses lectures.

## 4.2 Métriques suivies en continu (noms fermés)

Calculées sur fenêtres glissantes 24 h et 7 j, journalisées une fois par heure et à chaque événement §4.3 :

1. `agreementRate` : part des ticks actifs où `|a(t)| ≤ 0,005 U` (le modèle ne change rien).
2. `adjustmentAbsP50`, `adjustmentAbsP99` : percentiles de `|a(t)|` (U).
3. `capSaturationRate` : part des ticks où `|a(t)| = cap(t)` exactement (après facteur de couverture).
4. `coverageCutRate` : part des ticks où le facteur de couverture (§1 étape 6) a réduit ou annulé l'ajustement demandé.
5. `mlOriginShare`, `baselineOriginShare`, `unexplainedShare`, `originTickCount` (§4.1).
6. `vetoCount24h`, `vetoCount7d` : événements de véto hypo live (règle §1 étape 3 appliquée aux doses **effectives** : `excès(t) = D(t) − B(t)` reconstruit depuis le journal, comparé à 0,02 U sur les ticks suivis d'hypo).
7. `breakerState`, `breakerOpenCount7d` : état du circuit breaker (constantes du patron absorbé : 3 échecs consécutifs → 6 h).
8. `featureDriftMax` : pour chaque feature cœur (SPEC 1), `|moyenne24h − moyenneEntraînement| / écartTypeEntraînement` ; la métrique suivie est le maximum sur les features.
9. `featureMissingRate` : part des ticks dont au moins une feature cœur est absente ou non finie.
10. `inferenceFailureRate` : part des ticks actifs où l'inférence a échoué et la baseline pure a été servie.

## 4.3 Rétrogradation automatique — correspondance fermée déclencheur → action

Liste fermée : aucun autre déclencheur ne produit d'action automatique. Toute action prend effet **au prochain tick** (§2.5), est écrite au registre et notifiée à l'utilisateur.

| # | Déclencheur (seuil exact) | Action (unique) | Code |
|---|---|---|---|
| A1 | 1ᵉʳ véto hypo live en actif au palier ≥ 1 | **Cap réduit d'un palier** (rampe §3), compteur de palier remis à zéro | `RAMP_STAGE_DOWN_VETO` |
| A2 | Véto hypo live au palier 0, **ou** 2ᵉ véto dans une fenêtre glissante de 30 j | **Retour au modèle précédent de l'anneau** ; s'il n'y en a pas : **baseline pure** | `ROLLBACK_VETO` (ou `BASELINE_ONLY_AUDIT` si baseline pure) |
| A3 | `unexplainedShare > 20 %` sur 7 j glissants avec ≥ 2 000 ticks d'audit | Modèle courant → `QUARANTINED` (`QUARANTINE_ORIGIN`) ; **baseline pure** immédiate (un défaut d'attribution est un défaut d'intégration : on ne fait pas confiance au modèle précédent pour l'effacer, on coupe le ML) | `QUARANTINE_ORIGIN` |
| A4 | Sortie d'inférence non finie en production, ou hash d'artefact incohérent au rechargement | Modèle courant → `QUARANTINED` ; **retour au modèle précédent de l'anneau** s'il passe la revérification de hash, sinon **baseline pure** | `QUARANTINE_NONFINITE_PROD` / `QUARANTINE_HASH` |
| A5 | Circuit breaker : 1ʳᵉ ouverture imputable au modèle actif | ML suspendu **6 h** (baseline pure pendant le refroidissement, constantes `TrainingCircuitBreaker`), modèle restant `ACTIVE` | journalisé, pas de code de transition |
| A6 | Circuit breaker : 2ᵉ ouverture imputable au modèle actif dans 7 j glissants | **Retour au modèle précédent de l'anneau** ; s'il n'y en a pas : **baseline pure** | `ROLLBACK_BREAKER` |
| A7 | `featureMissingRate > 1 %` sur 24 h glissantes (≥ 250 ticks) | **Baseline pure** immédiate, modèle restant `ACTIVE` en attente : reprise automatique de l'ajustement dès que `featureMissingRate < 0,1 %` sur 6 h consécutives (défaut d'entrée, pas un défaut du modèle : on ne le punit pas, on cesse de l'écouter) | journalisé, pas de code de transition |
| A8 | `capSaturationRate > 30 %` sur 24 h glissantes (≥ 250 ticks) | **Cap réduit d'un palier** ; au palier 0 : pas de descente possible, alerte seule et gel de la rampe 7 j | `RAMP_STAGE_DOWN_VETO` (réutilisé, détail « saturation ») |
| A9 | `inferenceFailureRate > 5 %` sur 24 h glissantes (≥ 250 ticks) | **Retour au modèle précédent de l'anneau** ; s'il n'y en a pas : **baseline pure** | `ROLLBACK_AUDIT` |

**Véto en réel — précision d'application** : la règle du §1 étape 3 s'applique en actif aux **doses effectives** : pour chaque tick actif, dès que l'horizon de 60 min est échu, si une hypo `< 70 mg/dL` est survenue et `D(t) − B(t) > 0,02 U` (c'est-à-dire que l'ajustement réellement appliqué dépassait 0,02 U), l'événement est compté et A1/A2 s'appliquent. Un ajustement négatif ou nul ne peut jamais déclencher le véto.

## 4.4 Journalisé / alerté, sans action automatique

- Dérive des features modérée : `featureDriftMax > 3,0` sur 2 fenêtres de 24 h consécutives → **alerte + gel** de la rampe et des promotions (aucune montée de palier, aucun challenger promu) jusqu'à retour sous 3,0 ; pas de rétrogradation (la dérive peut être un changement physiologique réel, pas une faute du modèle).
- `agreementRate` qui chute de plus de 20 points entre deux fenêtres de 7 j ; `adjustmentAbsP99` durablement au cap sans saturation franche ; variation de TDD, de TIR ou de score `PerformanceScorer` entre périodes : **journalisés et affichés** (écran d'état, SPEC 5), jamais d'action — ces grandeurs sont confondues par la physiologie, les repas et les changements de profil.
- Ouverture du circuit breaker imputable à un **entraînement de candidat** (modèle actif sain) : journalisée ; par la règle R-CB absorbée, un candidat rejeté ne compte même pas comme échec du breaker quand un modèle est en service.
- Chaque passage de porte, chaque transition de phase, chaque changement de palier : journalisé au registre (§2), sans alerte utilisateur sauf activation, rétrogradation et quarantaine, qui sont **toujours notifiées**.

---

# §5. Hypothèses non vérifiées dans l'arbre et limites de la présente spec

1. **Tip non revérifiable** : l'arbre `~/scratch-aimi-tip` est extrait sans métadonnées git ; l'appartenance à la branche `kmp-aimi-migration-study` au tip `dff1b419` est celle annoncée par la commande, non constatée par `git log`/`rev-parse`. Tous les faits du §0 sont en revanche lus dans les fichiers cités.
2. **Package `comparison` : réel mais à adapter.** `VirtualGlucoseEngine`, `KpiCalculator`, `PerformanceScorer` existent sous la forme décrite au §0. `DualEngineSimulator` existe comme **classe** dans le fichier `AimiSmbSimulator.kt` (il n'existe pas de fichier `DualEngineSimulator.kt`) et compare AIMI à OpenAPS SMB ; **aucun** harnais existant ne rejoue « baseline + candidat » contre l'historique : le mode de rejeu de l'étape 4 est à construire sur ces briques, il n'est pas disponible tel quel.
3. **Harnais de rejeu : réel pour le moteur KMP, pas encore pour le plugin Rust.** `aimi-testkit` rejoue des `AimiTickCapture` à travers l'interface `AimiEngine` ; or `AimiModelBundle` ne porte aujourd'hui que `uamSchemaId` et `uamSha256` — **aucun champ n'identifie un modèle cœur Rust** (ni `modelId`, ni hash d'artefact SPEC 3). L'étape 5 suppose l'extension de ce bundle par la SPEC 3 ; sans elle, la parité d'intégration du plugin ML ne peut pas être exécutée avec le harnais en l'état.
4. **Aucun registre, anneau, shadow ML, champion/challenger dans l'arbre.** Le store existant est mono-modèle (cible + `.bak`) ; il n'existe ni `model_registry.json`, ni états de cycle de vie, ni mode shadow du raffinement (le `refine()` absorbé est actif ou absent, jamais shadow), ni compteur de victoires. Le §2 est intégralement à construire.
5. **`InsulinOriginMeter` ne mesure pas ce que §4.1 lui fait mesurer.** Le patron oppose sortie modèle et plancher Autodrive dans `DetermineBasalAIMI2`, en mémoire seule, sans seuils ; l'adaptation en trois parts (ML / baseline / inexpliquée) et les seuils du §4 sont nouveaux. Au redémarrage de l'application, la fenêtre d'audit est vide : aucune rétrogradation fondée sur l'audit ne peut tirer avant 2 000 nouveaux ticks, ce qui est voulu.
6. **Ne pas confondre les deux « 5 % ».** `valLossTolerance = 1,05` (couche absorbée) autorise un candidat *moins bon* que l'incumbent ; la marge champion/challenger du cadre arrêté exige un candidat *meilleur* de 5 % en MAE de composition. La présente spec n'utilise que la seconde ; toute réutilisation de la constante absorbée comme marge serait une inversion de sens.
7. **Cadence des ticks.** `BLOCK_SIZE = 12` vaut 1 h à raison d'1 ligne / 5 min ; avec un CGM à 1 min, les comptages en ticks des seuils §3 (800 / 4 000) sont atteints plus vite que les durées (3 j / 14 j) — les deux conditions étant cumulatives, c'est la durée qui borne, ce qui est l'intention.
8. **Schéma de features absorbé ≠ V1.** `AimiSmbTrainer.INPUT_SIZE` vaut 21 features dont physio latente, mode patient et contexte causal ; la V1 cœur sans physio relève du schéma de la SPEC 1, absent de l'arbre vérifié. Aucune constante de schéma de la couche absorbée n'a été reprise pour la V1, seules les constantes de **portes** l'ont été.
9. **X du véto hypo (0,02 U), classes de couverture, paliers de rampe au-delà du palier 0 et seuils du §4.3** ne préexistent pas dans l'arbre : ce sont des définitions de la présente spec, fixées pour être testables, révisables uniquement par révision de la SPEC 4.

# §6. Dépendances vers les autres specs (références, sans redéfinition)

- **SPEC 1** — schéma de features cœur, détecteurs et identifiants de contextes, drapeau « repas déclaré » : consommés par §0.1 (tick éligible), §1 étape 6 (rapport de couverture), §3 (ligne voie lente 0 → 1), §4.2 (`featureDriftMax`, `featureMissingRate`).
- **SPEC 2** — table d'échantillons (provenance `modelId` par ligne, §2.5), journal d'entraînement (`trainingRunId`, §2.2), calcul du `datasetFingerprint`, split interne d'entraînement et chemin d'inférence de référence (§1 étape 5, variante premier modèle), journal shadow (§3).
- **SPEC 3** — format de modèle neutre versionné (`formatVersion`, `artifactFileName`, sérialisation de l'artefact, §2.2) et extension d'`AimiModelBundle` nécessaire à l'étape 5 (§5 point 3).
- **SPEC 5** — écran d'état : bouton de rollback manuel et bouton « Désactiver le ML » (§2.5), validations manuelles de première activation et du palier plafond (§3), affichage des modèles d'anneau « non restaurables » (§2.4), notifications (§4.4).

*Fin de la SPEC 4.*


---

# SPEC 5 — Plugin ML AIMI : implémentation dans le plugin AAPS

**Statut :** spécification d'implémentation, définitions arrêtées (pas d'options).
**Base vérifiée :** arbre extrait `~/scratch-aimi-tip`, branche `kmp-aimi-migration-study`, tip annoncé `dff1b419`. Lecture seule : aucun fichier du repo n'a été modifié pour produire cette spec. L'arbre extrait ne contient pas de `.git` ; le tip n'a donc pas pu être revérifié par `git log` — voir §7.
**Cadre arrêté (non rouvert) :** moteur Rust (entraînement + inférence téléphone, noyau partagé `no_std` avec l'inférence Pebble, inférence seule sur la montre) ; domicile du plugin = module `plugins/aimi-learning` ; V1 = tête SMB cœur sur données standard AAPS, sans physio ; baseline déterministe toujours calculée, ML en ajustement borné `refine(baseline)`, cap initial ±min(0,05 U ; 25 %) ; jamais de réinvocation du modèle, jamais de blend post-clamp ; couche de raffinement existante absorbée ; chaîne TFLite supprimée ; table d'échantillons BDD AAPS migration 36 → 37 (SPEC 1) ; pipeline d'entraînement Rust hors chemin du tick (SPEC 2) ; format neutre versionné (SPEC 3) ; registre JSON + anneau N=3, portes et champion/challenger (SPEC 4).

> **Convention de lecture des chemins.** Tous les chemins ci-dessous sont relatifs à la racine de l'arbre et ont été vérifiés présents, sauf mention explicite « À CRÉER » ou « INTROUVABLE » (§7). Les chemins « À CRÉER » sont des définitions de la présente spec, pas des constats.

---

## 0. État réel de l'arbre au départ (constats qui conditionnent tout le reste)

| Fait vérifié | Chemin réel |
|---|---|
| `aimi-learning` est une coquille : un seul fichier métier, `object AimiLearning { fun hello() }`, dépend uniquement de `:plugins:aimi-contracts`, cibles `jvm` + frameworks iOS statiques `AimiLearning` | `plugins/aimi-learning/src/commonMain/kotlin/app/aaps/plugins/aimilearning/AimiLearning.kt` ; `plugins/aimi-learning/build.gradle.kts` |
| `aimi-contracts` contient déjà le reçu de modèles : `AimiModelBundle(uamSchemaId: String, uamSha256: String?)`, sérialisable, porté par `AimiTickCapture` | `plugins/aimi-contracts/src/commonMain/kotlin/app/aaps/plugins/aimicontracts/AimiEngineTypes.kt` ; `…/AimiTickCapture.kt` |
| Le tick vit dans `DetermineBasalAIMI2.kt` (15 344 lignes), classe `DetermineBasalaimiSMB2`, point d'entrée public `fun determine_basal(...) : RT` (l. 14621) qui délègue à `AimiDetermineBasalTickOrchestrator.run(this, ctx)` sous `AimiLoopTelemetry.traceDetermineBasalTick` | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/DetermineBasalAIMI2.kt` |
| La BDD est à `DATABASE_VERSION = 36` | `database/impl/src/commonMain/kotlin/app/aaps/database/AppDatabase.kt` |
| Aucun artefact Rust, aucun `build.rs`, aucun `.so`/XCFramework AIMI n'existe dans l'arbre | vérifié par recherche globale (`*.rs`, `Cargo.toml` : absents) — voir §7 |
| Les SPEC 1 à 4 ne sont pas des fichiers de l'arbre | aucun fichier correspondant sous `docs/` ni `_docs/` — leurs interfaces sont consommées ici comme contrats externes (§7) |

---

## 1. (a) Points d'intégration exacts, fichier par fichier

### 1.1 Capture au tick : tampon d'échantillon et résolution à +30 min

#### 1.1.1 Patron existant — `SmbTrainingRowBuffer` (à répliquer, pas à réinventer)

Fichier réel : `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/SmbTrainingRowBuffer.kt` (220 lignes, `internal class`, verrou `AapsLock`, file `ArrayDeque<PendingRow>`, cap `MAX_PENDING_ROWS = 64`).

Méthodes réelles, à reprendre à l'identique dans leur principe pour le tampon BDD :

| Méthode réelle | Signature réelle | Rôle |
|---|---|---|
| `enqueue` | `fun enqueue(timestampMs: Long, valuesHead: String, valuesTail: String)` | Ajoute la ligne du tick ; écrase les plus anciennes au-delà du cap. |
| `stampDeliveredUnits` | `fun stampDeliveredUnits(tickKey: Long, deliveredUnits: Double?)` | Lie le label (dose réellement délivrée) en fin de tick, par appariement sur `tickKey` ; `null` = dose inconnue (ligne rendue avec label vide, écartée par l'entraîneur), `0.0` = tick ayant choisi de ne rien donner (fait d'apprentissage valide). |
| `stampOrigin` | `fun stampOrigin(tickKey: Long, smbModelU: Double?, smbFloorU: Double?, bindingStage: String?, originOwner: String?, smbMpcRequestedU: Double?)` | Estampille les champs d'origine en fin de tick, même appariement par `tickKey` ; un tick sans ligne propre n'estampille rien. |
| `fillRealisedOutcomes` | `fun fillRealisedOutcomes(nowMs: Long, observedBg: Double)` | À chaque tick, remplit `bgRealisedAfter` des lignes dont l'âge ∈ [`OUTCOME_HORIZON_MIN_MS` = 20 min, `OUTCOME_HORIZON_MAX_MS` = 45 min] ; horizon nominal `OUTCOME_HORIZON_MS` = 30 min. Une glycémie non finie ou ≤ 0 ne remplit rien ; une ligne jamais remplie part avec un outcome vide, jamais avec une valeur périmée. |
| `drainWritableRows` | `fun drainWritableRows(nowMs: Long): List<String>` | Retire et rend, plus anciennes d'abord, les lignes dont la fenêtre d'outcome est close. |
| `pendingCount` | `fun pendingCount(): Int` | Diagnostique/tests. |

Points d'appel réels dans le tick (mêmes ancres pour la version BDD) :

- Champ : `private val smbTrainingRowBuffer = SmbTrainingRowBuffer()` (l. 9375) + clé de tick partagée `private var smbTrainingRowTickKey: Long` (le `dateUtil.now()` bouge entre l'enqueue et l'estampillage ; la clé figée est la seule garantie d'appariement).
- Enqueue : `logDataMLToCsv(predictedSMB: Float)` (l. 10972) — appelle `fillRealisedOutcomes(nowMs, bg)` **puis** `enqueue(...)`, pose `work.smbTrainingRowEnqueuedThisTick = true`. Appelée via le hook `logDataMl` de `SmbInstructionExecutor.Hooks` (branchement l. 12826 et suivantes, dans l'appel `SmbInstructionExecutor.execute(...)`, l. 12783).
- Estampillage + flush de queue de tick : `stageAndFlushSmbTrainingRow(ctx: AimiTickContext, finalResult: RT?)` — rattrapage des ticks qui n'ont pas traversé l'exécuteur SMB (Autodrive autoritaire, retours précoces repas/Meal Advisor), puis `stampDeliveredUnits(tickKey = smbTrainingRowTickKey, deliveredUnits = finalResult?.let { it.units ?: 0.0 })`, puis `flushWritableTrainingRows(ctx.currentTime)`.
- Flush : `flushWritableTrainingRows(nowMs: Long)` → `drainWritableRows(nowMs)` → écriture par `AimiTrainingCsvWriter.appendRowWithFallback(...)` (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/AimiTrainingCsvWriter.kt`).

#### 1.1.2 Définition SPEC 5 — le tampon BDD

**À CRÉER** dans `plugins/aimi-learning` : `plugins/aimi-learning/src/commonMain/kotlin/app/aaps/plugins/aimilearning/SmbSampleBuffer.kt`, classe `SmbSampleBuffer`, copie structurelle de `SmbTrainingRowBuffer` avec trois substitutions et aucune autre différence de sémantique :

1. `PendingRow` porte le vecteur typé de la SPEC 1/L0 (`SmbSampleDraft`, §1.2.1) au lieu des deux demi-chaînes CSV `valuesHead`/`valuesTail` ; les champs tardifs restent : `deliveredUnits: Double?`, champs d'origine de SPEC 1, `bgRealisedAfter: Double?`.
2. `render(row)` est remplacé par `toEntity(row): SmbSampleEntity` (entité SPEC 1) ; les constantes d'horizon sont reprises à l'identique : 20/30/45 min, cap 64 lignes.
3. `drainWritableRows` devient `drainWritableSamples(nowMs: Long): List<SmbSampleEntity>`.

**Insertion dans le tick** (`DetermineBasalAIMI2.kt`, modifications conceptuelles exactes) :

- Nouveau champ à côté de l. 9375 : `private val smbSampleBuffer = SmbSampleBuffer()` et réutilisation de la même clé `smbTrainingRowTickKey` (une seule clé pour les deux tampons pendant la double écriture, §1.5.1 ; après l'arrêt CSV, la clé reste, renommée en commentaire seulement).
- Dans `logDataMLToCsv` : après l'`enqueue` CSV existant, construire le `SmbSampleDraft` depuis les **mêmes valeurs déjà calculées** (les 10 features de base + `predictedSMB` + horodatage) et appeler `smbSampleBuffer.enqueue(...)`. Aucun recalcul, aucune lecture nouvelle (ni prefs, ni BDD, ni pompe) à cet endroit.
- Dans `stageAndFlushSmbTrainingRow` : après `stampDeliveredUnits` CSV, appeler `smbSampleBuffer.stampDeliveredUnits(...)` et `smbSampleBuffer.stampOrigin(...)` avec les mêmes arguments ; l'estampillage d'origine existant (appel `smbTrainingRowBuffer.stampOrigin(...)` l. 7579, dans le chemin d'export) est doublé au même endroit pour le tampon BDD.
- À chaque tick, dans `logDataMLToCsv` avant l'enqueue : `smbSampleBuffer.fillRealisedOutcomes(nowMs, bg)` en miroir de l'appel CSV.

**Qui écrit en base.** Le DAO de la SPEC 1 (`SmbSampleDao`, module `database/impl`, migration 36 → 37) n'est **jamais** appelé par `DetermineBasalAIMI2`. L'écriture est faite par un composant nouveau de `aimi-learning` :

- **À CRÉER** `plugins/aimi-learning/src/commonMain/kotlin/app/aaps/plugins/aimilearning/SmbSampleWriter.kt` : `class SmbSampleWriter(dao: SmbSampleDao, scope: CoroutineScope /* aapsIoDispatcher */, logger: AAPSLogger)` exposant `fun submit(samples: List<SmbSampleEntity>)` (non bloquant, file interne bornée à 256 entités, débordement = abandon de la plus ancienne + compteur).
- Le tick appelle uniquement, en queue de tick (dans le successeur de `flushWritableTrainingRows`, nommé `flushWritableSamples(nowMs)`) : `smbSampleWriter.submit(smbSampleBuffer.drainWritableSamples(nowMs))`. L'insertion Room (`dao.insertAll`) a lieu dans la coroutine du writer, sur le dispatcher I/O.

**Règle de coût par tick (normative).** Sur le chemin de décision : au plus (i) un `enqueue` en mémoire, (ii) des estampillages en mémoire, (iii) un `drain` + un `submit` non bloquant par tick. **Interdit sur le chemin du tick : toute I/O synchrone** — pas d'appel DAO, pas d'écriture fichier, pas d'attente de coroutine (`runBlocking`, `join`, verrou fichier). Le coût ajouté au tick est O(1) amorti (file bornée à 64). Un tick ne peut jamais être retardé, ni échouer, à cause de la capture.

**Échec d'écriture — journalisation (normative).** Dans `SmbSampleWriter`, tout échec d'`insertAll` est rattrapé (`runCatching`) et produit exactement : un `aapsLogger.error(LTag.APS, "AIMI_ML sample insert failed: n=<count> firstTs=<ts> cause=<message>")`, l'incrément d'un compteur d'échecs exposé à l'écran d'état (§2.2), et l'abandon du lot (pas de rejeu : un échantillon perdu est un trou de corpus, jamais un risque de dose). Aucune exception ne remonte vers le tick. Trois échecs consécutifs ouvrent le même disjoncteur que l'entraînement (§1.6.2, `TrainingCircuitBreaker`) pour la capture : capture suspendue, baseline et boucle inchangées, état visible à l'écran d'état.

### 1.2 Appel d'inférence : le seam

#### 1.2.1 Le port dans `aimi-contracts`

**À CRÉER** `plugins/aimi-contracts/src/commonMain/kotlin/app/aaps/plugins/aimicontracts/AimiSmbRefiner.kt` :

```kotlin
package app.aaps.plugins.aimicontracts

import kotlinx.serialization.Serializable

/** Vecteur de features typé de la tête SMB V1 (schéma L0 / SPEC 1). L'ordre est celui du ModelSpec (SPEC 3). */
@Serializable
data class SmbFeatureVector(
    val schemaId: String,          // ex. "aimi-smb-core-v1"
    val values: List<Float>,       // taille == featureCount du ModelSpec ; NaN interdit (sanitisé avant l'appel)
)

/** Référence à un modèle résolu pour ce tick : identité + intégrité, aucun contenu. */
@Serializable
data class ModelRef(
    val modelId: String,           // id du registre (SPEC 4)
    val modelVersion: String,      // version du format neutre (SPEC 3)
    val formatVersion: Int,        // version de format portée par l'artefact
    val kernelMinVersion: Int,     // version minimale du noyau Rust exigée par l'artefact
    val sha256: String,            // digest de l'artefact, vérifié au chargement
    val role: ModelRole,           // CHAMPION ou CHALLENGER (shadow)
)

@Serializable
enum class ModelRole { CHAMPION, CHALLENGER }

/**
 * Port d'inférence de la tête SMB. Contrat :
 * - retourne l'ajustement en unités d'insuline (delta signé, avant clamp), ou null ;
 * - null = pas de modèle, modèle rejeté, noyau absent, ou erreur interne : l'appelant garde la baseline ;
 * - ne lève JAMAIS d'exception qui traverse la frontière : toute erreur est convertie en null côté implémentation ;
 * - synchrone, O(1), sans I/O, sans allocation de modèle : l'artefact est chargé hors tick (§1.3).
 */
fun interface AimiSmbRefiner {
    fun refineDelta(model: ModelRef, features: SmbFeatureVector): Float?
}
```

L'appelant (tick) applique ensuite, et lui seul : `delta.coerceIn(-cap, +cap)` avec `cap = min(0.05f, 0.25f * baseline)` au départ (constantes SPEC 4, pas de préférence utilisateur en V1), puis `refined = baseline + delta`. Si le port retourne `null`, `refined = baseline`. **Le clamp vit côté appelant, pas dans le noyau** : c'est ce qui rend le cap auditable dans le code Kotlin et identique sur téléphone et montre.

#### 1.2.2 Ce que devient `AimiModelBundle`

Aujourd'hui (`AimiEngineTypes.kt`) : `AimiModelBundle(uamSchemaId: String, uamSha256: String?)` — un reçu du seul modèle UAM/TFLite.

Définition cible (même fichier, même module) :

```kotlin
@Serializable
data class AimiModelBundle(
    val models: List<ModelRef> = emptyList(),   // résolus par le registre (SPEC 4) avant le tick
    // Champs UAM conservés uniquement jusqu'au lot L5, puis supprimés avec la chaîne TFLite (§1.4) :
    val uamSchemaId: String = "",
    val uamSha256: String? = null,
)
```

Le remplissage de `models` est fait par le shell (Android/iOS) au moment de la construction de `AimiTickCapture`/`AimiInputSnapshot`, à partir du registre SPEC 4 ; le moteur ne lit ni le registre ni le disque. Un `models` vide est un état valide : baseline pure.

#### 1.2.3 Qui installe l'implémentation Rust (Metro)

Le patron d'installation actuel des predictors, à remplacer point pour point :

- Commun : `OpenAPSAIMIPlugin.onStart()` (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/OpenAPSAIMIPlugin.kt`, l. 498-509) fait `installBundledUamModel()` puis `AimiUamHandler.installPredictor(aimiPlatformUamPredictor())`.
- Android : `internal actual fun aimiPlatformUamPredictor() = AimiModelHandler.predictor` — `plugins/aps/src/androidMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/AimiUamInference.android.kt`.
- iOS : `internal actual fun aimiPlatformUamPredictor() = IosUamPredictor` — `plugins/aps/src/iosMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/AimiUamInference.ios.kt`.
- JVM/desktop : actual = `null` — `plugins/aps/src/jvmMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/AimiUamInference.jvm.kt`.

Définition cible :

- **À CRÉER** dans `aimi-contracts` : `expect fun aimiPlatformSmbRefiner(): AimiSmbRefiner?` (fichier `AimiSmbRefinerPlatform.kt`), sur le modèle exact de l'expect `aimiPlatformUamPredictor()` de `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/AimiUamInference.kt`.
- Android actual : **À CRÉER** `plugins/aimi-learning/src/androidMain/kotlin/app/aaps/plugins/aimilearning/RustSmbRefiner.android.kt` — retourne l'adaptateur JNI (§1.3.1) ou `null` si le chargement natif a échoué.
- iOS actual : **À CRÉER** `plugins/aimi-learning/src/iosMain/kotlin/app/aaps/plugins/aimilearning/RustSmbRefiner.ios.kt` — retourne l'adaptateur cinterop du XCFramework (§1.3.2) ou `null`.
- JVM actual : `null` (baseline pure sur desktop, comme aujourd'hui pour UAM).
- Installation : dans `OpenAPSAIMIPlugin.onStart()`, à la place du bloc UAM (l. 498-509, supprimé au lot L5), une ligne : `AimiSmbRefinerHolder.install(aimiPlatformSmbRefiner())` où `AimiSmbRefinerHolder` (**À CRÉER**, `aimi-learning`, commun) est l'équivalent de `AimiUamHandler.installPredictor` : champ `@Volatile`, installée une fois, lue par le tick sans DI dans le chemin chaud — c'est le patron déjà en vigueur pour le predictor UAM et pour `AimiUamHandler.installConfidenceSupplier`, conservé pour ne pas mettre Metro sur le chemin du tick.
- Le graphe Metro n'est touché qu'en périphérie : le binding iOS existant `IosAimiPlatformBindings` (`plugins/aps/src/iosMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/di/IosAimiPlatformBindings.kt`, `@ContributesTo(AppScope::class) @BindingContainer`, `@Provides @SingleIn(AppScope::class)`) reçoit un `@Provides` supplémentaire exposant le `SmbSampleDao` et le `SmbSampleWriter` côté iOS ; côté Android, le DAO vient du graphe `database/impl` existant (`database/impl/src/androidMain/kotlin/app/aaps/database/di/AppDatabaseBuilder.kt`) sans nouveau module. Aucun binding Metro nouveau dans `DetermineBasalaimiSMB2` : la classe garde ses champs privés simples (patron `smbTrainingRowBuffer`, « not @Inject, not @Singleton »).

#### 1.2.4 Ordre d'appel dans le tick (normatif)

Dans l'exécuteur SMB (`SmbInstructionExecutor`, `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/smb/SmbInstructionExecutor.kt`), le hook actuel est `Hooks.refineSmb`, branché (l. 12826) sur `neuralnetwork5(...)`. Définition cible, en un seul point :

```
1. baseline = <calcul déterministe actuel de l'exécuteur, inchangé>   // inclut calculateSMBFromModel() tant que L5 n'a pas retiré UAM, voir §1.4

**Baseline et label écrits dans l'échantillon natif (normatif — revue du 19 nov. 2026, points 2 et 3).** Cette valeur `baseline` — la baseline réelle de l'exécuteur, avant ajustement ML — est celle que le tampon (§1.1.2) écrit dans `baselineSmbU` de chaque ligne native, avec `baselineFormulaVersion = EXECUTOR_V1 (2)`. **Le label natif est `PRE_CAP`** : `labelSmbU` est capturé au moment de la composition, **avant** `FinalizeAndCapSmb` et avant les limites d'enactment — un label post-caps apprendrait au modèle à anticiper les réductions des gardes, appliquées ensuite une seconde fois. La dose réellement délivrée est tamponnée séparément dans `deliveredSmbU` à la résolution (audit décidé-vs-délivré), et `predictedActiveU` reçoit l'ajustement `a(t)` effectivement appliqué (après clamp et facteur de couverture), que la SPEC 2 retranche du label pour couper la boucle d'auto-entraînement. La formule proxy de la SPEC 1 (§3.6) n'est jamais écrite sur une ligne native : elle ne sert qu'aux lignes reconstruites du bootstrap, en criblage et en vérification de chaîne (SPEC 2 étape 5, SPEC 4 « Évidence des portes »). Le cap du §1.2.1 est toujours calculé sur cette baseline exécuteur, au tick d'application.
2. si interrupteur "ajustement" (§2.1) actif ET refiner installé ET ModelRef CHAMPION présent :
       delta = refiner.refineDelta(champion, features)               // Float?, jamais d'exception
       refined = baseline + clamp(delta)  si delta != null, sinon baseline
   sinon refined = baseline                                            // shadow : voir §3, lot L4 (le CHALLENGER est évalué ici, journalisé, jamais appliqué)
3. refined entre dans la suite INCHANGÉE de l'exécuteur puis dans FinalizeAndCapSmb
   (plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/effects/FinalizeAndCapSmb.kt,
    decideFinalizeAndCapSmb) : gardes, maxIOB, LGS, caps terminaux — après refine, jamais avant-dernier.
```

Interdits (normatifs) : aucun second appel au port après `FinalizeAndCapSmb` ; aucun mélange pondéré du résultat du port avec une autre prédiction ; aucun plancher/plafond appliqué après les caps terminaux au nom du ML.

### 1.3 Chargement du noyau Rust

**État actuel :** rien. Aucun des artefacts ci-dessous n'existe ; ce sont des définitions.

#### 1.3.1 Android

- Artefact : `libaimi_kernel.so`, produit par le crate Rust du SPEC 2/3 (cible `aarch64-linux-android` et `armv7-linux-androideabi` ; `x86_64-linux-android` pour l'émulateur/tests uniquement, non livré en production).
- Emplacement dans le module : `plugins/aimi-learning/src/androidMain/jniLibs/<abi>/libaimi_kernel.so` (artefacts copiés par la tâche Gradle du lot L2, jamais commités à la main ; le `.gitignore` du module les couvre).
- Chargement : **À CRÉER** `plugins/aimi-learning/src/androidMain/kotlin/app/aaps/plugins/aimilearning/RustKernel.android.kt` :

```kotlin
object RustKernel {
    // Chargé une fois, par OpenAPSAIMIPlugin.onStart via l'actual du refiner. Jamais depuis le tick.
    val loadState: LoadState // LOADED(version) | FAILED(cause)
    fun init() { System.loadLibrary("aimi_kernel"); nativeCheckVersion() }
    external fun nativeKernelVersion(): Int
    external fun nativeRefineDelta(modelBytes: ByteArray, features: FloatArray): Float  // NaN = erreur côté Rust
}
```

L'adaptateur `AimiSmbRefiner` convertit `NaN`/exception JNI en `null`. Les octets du modèle sont passés au noyau **au chargement du modèle** (hors tick, §1.3.3), pas à chaque appel : l'appel tick ne passe que le `FloatArray`.

#### 1.3.2 iOS

- Artefact : `AimiKernel.xcframework` (slices `ios-arm64` + `ios-arm64-simulator`), produit par le même crate (`aarch64-apple-ios`, `aarch64-apple-ios-sim`), API C `no_std` du noyau partagé.
- Liaison : cinterop Kotlin/Native, définition **À CRÉER** `plugins/aimi-learning/src/nativeInterop/cinterop/aimikernel.def` (modèle : `plugins/aps/src/nativeInterop/cinterop/tflite.def`, supprimé au lot L5), XCFramework référencé depuis le framework statique `AimiLearning` déjà déclaré dans `plugins/aimi-learning/build.gradle.kts`.
- Chargement : pas de `loadLibrary` sur iOS — liaison statique ; « chargement » = résolution du symbole + appel `aimi_kernel_version()` à l'initialisation (§1.3.3). Un XCFramework absent casse le lien, donc le build, jamais le runtime : c'est le comportement voulu (échec à la CI, pas sur le téléphone).

#### 1.3.3 Initialisation et version

- Quand : une fois par démarrage d'application, dans `OpenAPSAIMIPlugin.onStart()` (à côté de l'actuel `AimiSmbTrainer.loadModel(storage, aimiDirectory)`, l. 541), sur le scope I/O du plugin (`aimiPluginIoScope`). Par qui : le shell de plateforme via l'actual du §1.2.3. Jamais depuis `determine_basal`.
- Séquence : (1) charger le natif ; (2) lire `kernelVersion` ; (3) charger le registre (SPEC 4) et, pour le `ModelRef` champion, vérifier `artefact.formatVersion` lisible par le noyau et `kernelVersion >= artefact.kernelMinVersion` et `sha256` conforme ; (4) passer les octets au noyau ; (5) seulement alors, marquer le refiner « prêt ».
- La version du noyau est exposée par `RustKernel.nativeKernelVersion()` / `aimi_kernel_version()` et affichée à l'écran d'état (§2.2). Toute incompatibilité de version = modèle refusé (pas « chargé quand même »), journal `aapsLogger.error(LTag.APS, "AIMI_ML kernel/format mismatch: kernel=<v> format=<f> minKernel=<m> model=<id>")`.

#### 1.3.4 Échec de chargement — repli exact (normatif)

Si le `.so` ne se charge pas, si le symbole est absent, ou si la vérification de version échoue :

1. `aimiPlatformSmbRefiner()` retourne `null` (Android/JVM) ou l'adaptateur retourne `null` à tout appel (iOS) ;
2. le tick suit le chemin « pas de modèle » du §1.2.4 : **baseline pure, à l'identique d'un tick sans ML** ;
3. l'état « noyau indisponible » est posé une fois (champ volatile + ligne `AAPSLogger.error`) et affiché à l'écran d'état (§2.2, champ « Noyau Rust ») ;
4. **aucune boucle de retry sur le chemin du tick** : un nouvel essai de chargement n'a lieu qu'au prochain `onStart()` du plugin ou sur action explicite de l'utilisateur depuis l'écran d'état (bouton « Réessayer le chargement ») — règle écrite, testée (§3, L2) ;
5. l'entraînement (SPEC 2) est lui aussi désactivé proprement dans cet état : sans noyau, pas d'entraînement, pas de publication ; la capture (§1.1) continue (elle ne dépend pas du noyau).

### 1.4 Remplacement des handlers TFLite — liste exhaustive des suppressions

Toutes les suppressions ont lieu au lot L5 (§3), en un seul commit de bascule, jamais avant que le shadow Rust (L4) soit vert.

| # | Élément réel (chemin vérifié) | Sort au L5 | Remplaçant |
|---|---|---|---|
| 1 | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/AimiUamHandler.kt` — `object AimiUamHandler`, `AimiUamPredictor`, `predictSmbUam`, `confidenceOrZero` | **Supprimé pour la partie inférence** (`predictor`, `installPredictor`, `predictSmbUam`). La confiance UAM (`runtimeConfidence`, `confidenceSupplier`, `confidenceOrZero`) n'est pas du TFLite : elle est **conservée** et déplacée telle quelle dans `aimi-learning` (`UamConfidenceHolder.kt`, À CRÉER) car les gardes la lisent en ~15 points du tick (ex. l. 1869, 2787, 3241, 11345). | Inférence : `AimiSmbRefiner` (§1.2.1). Confiance : déplacement sans changement de sémantique. |
| 2 | `plugins/aps/src/androidMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/AimiModelHandler.kt` — `object AimiModelHandler`, `org.tensorflow.lite.Interpreter`, lit `Documents/AAPS/ml/modelUAM.tflite` | **Supprimé, sans remplaçant.** | — |
| 3 | `plugins/aps/src/iosMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/IosUamPredictor.kt` — `object IosUamPredictor : AimiUamHandler.AimiUamPredictor` | **Supprimé, sans remplaçant.** | — |
| 4 | `plugins/aps/src/iosMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/IosUamTflite.kt` (86 lignes, cinterop TFLite C) + `plugins/aps/src/nativeInterop/cinterop/tflite.def` + `uam_tflite.h` + bloc cinterop/linker TFLite C 2.4.0 dans `plugins/aps/build.gradle.kts` (fin de fichier : `-force_load libtensorflow-lite.a`, `tflite-24-device-arm64`/`tflite-24-sim-arm64`) + scripts `plugins/aps/src/tfliteParity/build-uam24-*.sh`, `uam24-common.sh`, `uam24_runner.c`, `check-uam24-*.sh`, `run-uam24-x64.sh` | **Supprimés, sans remplaçant.** | cinterop `aimikernel.def` (§1.3.2). |
| 5 | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/AimiUamInference.kt` — `expect fun aimiPlatformUamPredictor()` + `object AimiUamInference` (`MODEL_RELATIVE_PATH`, `sanitizeWithCount`, `doseFromRaw`) | **Supprimé.** La sanitisation (non-fini → neutre, comptée) est reprise comme fonction pure dans `aimi-contracts` (`SmbFeatureSanitizer`, À CRÉER) car le contrat « NaN interdit » du §1.2.1 en a besoin ; `MODEL_RELATIVE_PATH` et `doseFromRaw` : sans remplaçant. | `SmbFeatureSanitizer` (partiel). |
| 6 | Actuals : `…/androidMain/…/AimiUamInference.android.kt`, `…/iosMain/…/AimiUamInference.ios.kt`, `…/jvmMain/…/AimiUamInference.jvm.kt` | **Supprimés.** | Actuals `aimiPlatformSmbRefiner()` (§1.2.3). |
| 7 | `installBundledUamModel` : commun `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/AimiUamModelInstall.kt` (`object AimiUamModelInstall`) + actuals `AimiUamModelInstall.android.kt` (ressource `/aimi/modelUAM.tflite`), `AimiUamModelInstall.ios.kt` (bundle), `AimiUamModelInstall.jvm.kt` (`NOT_BUNDLED`) ; tâche Gradle `copyBundledUamModel` et `androidMain.resources.srcDir(bundledUamModel)` dans `plugins/aps/build.gradle.kts` ; appel dans `OpenAPSAIMIPlugin.onStart` (l. 502) | **Supprimés, sans remplaçant** : le plugin ML ne livre plus de modèle embarqué ; tout modèle vient du registre (SPEC 4) après entraînement ou import B0. | — |
| 8 | Dépendances dans `plugins/aps/build.gradle.kts`, bloc `androidMain` : `implementation("org.tensorflow:tensorflow-lite:2.4.0")`, `implementation("org.tensorflow:tensorflow-lite-support:0.1.0")`, `implementation("org.tensorflow:tensorflow-lite-metadata:0.1.0")` (l. 124-126) | **Supprimées.** Aucune entrée `tensorflow` n'existe dans `gradle/libs.versions.toml` (vérifié : coordonnées en dur dans le build du module) — rien à retirer du catalogue. La dépendance ONNX (`onnxruntime-android`, même bloc) n'est **pas** TFLite : hors périmètre, inchangée. | — |
| 9 | Source sets `tfliteParity` et `tfliteJvm` : câblés dans `plugins/aps/build.gradle.kts` (`jvmTest`/`iosTest`/`androidHostTest` : `kotlin.srcDir("src/tfliteParity/kotlin")`, `kotlin.srcDir("src/tfliteJvm/kotlin")`) ; contenus : `plugins/aps/src/tfliteParity/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/UamTfliteCorpus.kt`, `UamFloatBits.kt`, `UamFloatBitsTest.kt`, `plugins/aps/src/tfliteJvm/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/UamTfliteModelHashTest.kt` | **Supprimés** (câblage + contenus), sauf le corpus : voir ligne 11. | Tests de conformité du format neutre (SPEC 3, lot L2/L3). |
| 10 | Ressource modèle : `plugins/aps/src/tfliteParity/modelUAM.tflite` (copie unique en git, source de la tâche `copyBundledUamModel` et du build iOS) | **Supprimée du produit au L5.** Conservée hors produit jusqu'à la fin du L3 (voir ligne 11). | Artefact au format neutre (SPEC 3). |
| 11 | Corpus de parité `UamTfliteCorpus` (`…/tfliteParity/…/ml/UamTfliteCorpus.kt`, vecteurs + `vectors.txt` dans `plugins/aps/src/tfliteParity/`) | **Règle (normative) :** au lot L3, le corpus devient le **test d'acceptation du convertisseur** : le convertisseur hors-ligne doit reproduire, sur ces vecteurs, les sorties TFLite de référence dans la tolérance SPEC 3. À la bascule L5, le corpus et ses vecteurs sont **retirés de l'arbre produit** ; une copie archivée (vecteurs + sorties attendues, sans le binaire `.tflite`) est conservée comme fixture du test de conformité du format dans `aimi-learning` (commonTest). Après L5, aucun test du produit ne dépend de TFLite. | Fixture de conformité SPEC 3. |
| 12 | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/UamInputSchemaValidator.kt` (`expectedFeatureCount`, `mismatchReason`) + son test `…/commonTest/…/UamInputSchemaValidatorTest.kt` | **Supprimé, sans remplaçant** : il ne sert que les deux predictors TFLite (Android et `IosUamPredictor`). La validation de taille du vecteur V1 est faite par le contrat du port (§1.2.1 : `values.size != featureCount` → `null`), pas par un validateur de shape TFLite. | Contrat du port. |
| 13 | Appels dans le tick : `calculateSMBFromModel()` (l. 12122, `AimiUamHandler.predictSmbUam(floatArrayOf(hour, weekend, bg, target, iob, deltas, TDD×4, steps×6), …)`) et son usage comme « fallback baseline » en tête de `neuralnetwork5` (l. 12198 : `val finalRefinedSMB = calculateSMBFromModel()`) ; tests `AimiUamInferenceTest`, `AimiUamModelInstallTest`, `BundledUamModelResourceTest`, `IosUamPredictorTest`, `UamTfliteIosParityTest` | **Supprimés.** Au L5, la baseline de l'exécuteur SMB est la baseline déterministe du lot L6 (§3) ; entre L4 et L5, le shadow Rust journalise sans toucher à ce chemin. | Baseline L6 + `refine(baseline)`. |

**Ce qui n'est PAS supprimé :** `DecideUamPostHypo` et l'hypothèse UAM (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/physio/UamHypothesisState.kt`, `UamHypothesisTuning.kt`, `effects/DecideUamPostHypo.kt`) — logique déterministe d'hypothèse repas, distincte de l'inférence TFLite ; `AimiUamConfidence` comme concept (§1.4 ligne 1).

### 1.5 Sort des CSV

#### 1.5.1 `oapsaimiML2_records.csv` — double écriture transitoire puis arrêt

État réel : chemin `private val csvfilePath by lazy { storage.file("oapsaimiML2_records.csv") }` (`DetermineBasalAIMI2.kt`, l. 8673) ; écrivain unique `AimiTrainingCsvWriter` via `flushWritableTrainingRows` ; lecteur entraînement `AimiSmbTrainer.trainNow` ; lecteur support `AimiSupportPackageContent.ML_CSV` (§1.5.2) ; archivage censuré `archiveCensoredTrainingCorpusOnce()` (marqueur `oapsaimiML2_corpus_restart_v1`) — inchangé pendant la transition.

- **Lots L1-L4 (double écriture) :** le tick écrit les deux : le CSV par le chemin actuel (tampon `SmbTrainingRowBuffer` → `AimiTrainingCsvWriter`) **et** la table par §1.1.2. L'entraîneur Rust (SPEC 2) lit **la table** ; l'ancien entraîneur Kotlin continue de lire le CSV tant qu'il n'est pas absorbé (§1.6) — chaque entraîneur ne lit qu'une source, jamais les deux. Objectif de la double écriture : prouver l'équivalence table ↔ CSV (test de parité du lot L7 : comptages et labels identiques à ±0 ligne sur 7 jours de rejeu).
- **Lot L5 (arrêt) :** l'écriture CSV cesse (suppression de l'appel `flushWritableTrainingRows` et du tampon CSV du tick ; les fichiers `SmbTrainingRowBuffer.kt`, `AimiTrainingCsvWriter.kt` ne sont supprimés que si plus aucun autre consommateur ne les référence — `AimiTrainingCsvWriter` sert aussi `oapsaimi2_records.csv`, voir §1.5.3). Le fichier existant sur le téléphone n'est ni effacé ni migré : il reste lisible par l'export (§1.5.2) jusqu'à sa rétention (§1.5.5).
- **Après L5 :** la table est la seule source d'échantillons. Aucune réactivation de l'écriture CSV, même en cas d'échec du writer BDD (règle §1.1.2 : trou de corpus accepté, pas de repli fichier sur le chemin du tick).

#### 1.5.2 Package de support — export à la demande depuis la table

Nom réel vérifié : `AimiSupportPackageContent` — `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/advisor/diag/AimiSupportPackageContent.kt` (`internal object`, `fun write(out, report, storage, logger, nowMs): Int`), appelé par `AimiSupportPackageExporter` (même dossier). Aujourd'hui, l'entrée `ML_CSV = "oapsaimiML2_records.csv"` est le **tail** du fichier CSV (`AimiSupportCsvTail.Collector`, en-tête + lignes les plus récentes).

Définition cible (à partir du L5) :

- **À CRÉER** dans `aimi-learning` : `fun exportSmbSamplesCsv(dao: SmbSampleDao, sinceMs: Long, writer: Appendable)` — export **à la demande**, jamais en tâche de fond.
- Déclencheur : la construction du package de support, au même point où `AimiSupportPackageContent.addCsvTail(...)` est appelé aujourd'hui. `AimiSupportPackageContent.write(...)` reçoit en plus un fournisseur `smbCsvProvider: (() -> String?)?` ; quand il est non nul, l'entrée ZIP garde **le même nom** `oapsaimiML2_records.csv` (les outils externes, dont `scripts/aimi_replay_fixture.py` pour l'entrée décisions, et les habitudes de lecture du corpus, ne changent pas de nom d'entrée).
- Format produit : exactement le schéma CSV historique — en-tête `SmbRefinementFeatureSchema.trainingCsvHeaderLine()` tant que ce schéma vit (§1.6.4), puis l'en-tête L0/SPEC 1 — lignes triées par timestamp croissant. **Budget d'export (décision de Math, 19 nov. 2026) : fenêtre glissante des dernières 48 h au maximum** (24 h en variante légère) — c'est le budget historique du package de support, on n'exporte jamais le corpus entier ; lecture DAO paginée par curseur timestamp, jamais tout le corpus en mémoire.
- Avant L5 : le fournisseur est `null`, le comportement actuel (tail du fichier) est inchangé. Après L5 : si la table est vide, l'entrée est absente (même sémantique qu'un fichier manquant aujourd'hui : entrée sautée en silence, log info).

#### 1.5.3 `oapsaimi2_records.csv` — retrait

État réel : `private val csvfile2Path by lazy { storage.file("oapsaimi2_records.csv") }` (l. 8674) ; écrit par `logDataToCsv(predictedSMB, smbToGive)` (en-tête propre : `dateStr,hourOfDay,weekend,bg,targetBg,iob,…,smbGiven,dynamicPeak,adjustedDia`) via le hook `logData` de l'exécuteur SMB ; règle de rétention existante (§1.5.5). Aucun entraîneur ne le lit : c'est un journal d'observation, pas un corpus.

- **Retrait au lot L5** (même commit que l'arrêt ML2) : suppression de `logDataToCsv`, du hook `logData` et de `csvfile2Path`. **Ce qui le remplace : la table SPEC 1**, qui contient déjà, par construction, chaque colonne utile de ce journal (features, `predictedSMB`, dose délivrée, origine) avec en plus l'outcome à +30 min. L'export §1.5.2 couvre le besoin d'inspection hors téléphone.
- Le fichier existant n'est pas supprimé sur le téléphone ; sa règle de rétention (§1.5.5) est convertie en `RETIRE` au L5 pour archivage puis disparition naturelle.

#### 1.5.4 `basal_adaptive_records.csv` — inchangé

État réel : corpus du learner basal, écrit/lu par `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/learning/BasalNeuralLearner.kt` (`storage.file("basal_adaptive_records.csv")`, l. 557) et `BasalMlTrainingCoordinator.kt` (`CSV_FILE = "basal_adaptive_records.csv"`, l. 139 ; poids `basal_adaptive_weights.json`). **Hors V1** (canaux basaux H et N inchangés, §2.3/§c) : aucun changement d'écriture, de lecture, de schéma ni de rétention dans la présente spec. Toute convergence basal → table/Rust est post-V1 et hors périmètre.

#### 1.5.5 `AimiRetentionPolicy` — ce qui change

Fichier réel : `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/retention/AimiRetentionPolicy.kt` (`internal object`, `RULES: List<AimiRetentionRule>`, `DROP_GLOBS = [^backup_\d{8}_\d{6}\.csv$]`, `DROP_AFTER_DAYS = 7`, `STALE_DAYS = 90`).

Constat : **ni `oapsaimiML2_records.csv` ni `basal_adaptive_records.csv` n'ont de règle dans `RULES` aujourd'hui** ; seul `oapsaimi2_records.csv` y figure (`TRIM_LINES`, `hotLines = 2_000`, `archiveMonths = 3`, `hasHeader = true`).

Changements définis :

1. Au L5 : la règle `oapsaimi2_records.csv` passe de `TRIM_LINES(2000)` à `RETIRE(archiveMonths = 12, hasHeader = true)` — même traitement que les journaux déjà retirés (`oapsaimiHB_records.csv`, `oapsaimi_records.csv`, `bg.csv`).
2. Au L5 : ajout d'une règle `RETIRE(archiveMonths = 12, hasHeader = true)` pour `oapsaimiML2_records.csv` (il n'en avait aucune ; sans règle ajoutée, le fichier figé resterait géré par le seul mécanisme `STALE_DAYS`, insuffisant pour un corpus de cette taille).
3. Aucun changement pour `DROP_GLOBS`, `DROP_AFTER_DAYS`, ni pour les autres règles. La rétention **dans la table** (purge des échantillons résolus au-delà de la fenêtre SPEC 1) n'est pas du ressort de `AimiRetentionPolicy` (politique fichiers) : elle est définie par la SPEC 1 et exécutée par le DAO/writer, hors chemin du tick.
4. Test existant à mettre à jour : `plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPSAIMI/retention/AimiRetentionPolicyTest.kt`.

### 1.6 Absorption du raffinement

#### 1.6.1 Ce qui est repris tel quel dans `aimi-learning`

La machinerie du raffinement SMB actuel vit dans `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/ml/`. Elle devient celle du plugin, déplacée dans `plugins/aimi-learning/src/commonMain/kotlin/app/aaps/plugins/aimilearning/` (déplacement de package `…openAPSAIMI.ml` → `…aimilearning`, sans changement d'algorithme au déplacement ; les adaptations d'entrée/sortie CSV → table/registre sont celles des lots L7/L8) :

| Élément réel | Fichier réel | Ce qui en est repris |
|---|---|---|
| Entraîneur/orchestrateur | `AimiSmbTrainer.kt` (723 lignes, `object AimiSmbTrainer`) | Le cycle de vie : `loadModel(...)`, `maybeTrainAsync(...)` (fire-and-forget, jamais bloquant), `trainNow(...)`, `lastResult()`, `currentWaitingStatus()`, `lastAttemptAtMs()`, `lastTrainedAtMs()`, `dashboardSnapshot(...)`, le `trainMutex`, le scope `aapsIoDispatcher`, la persistance d'état. Le corps d'entraînement Kotlin (`NeuralModelTrainer.trainAndPublish` sur CSV) est remplacé au lot L8 par l'appel au pipeline Rust (SPEC 2) ; l'orchestration autour (schedule, portes, publication) reste celle-ci. |
| Portes de publication | dans `AimiSmbTrainer.kt` : `SMB_OUTPUT_RANGE = 0.0..5.0`, `SMB_MIN_OUTPUT_SPREAD = 0.05`, `SMB_MAX_BASELINE_ERROR_RATIO = 0.95`, `ConstantBaseline.RMSE_VS_MEAN` | Reprises comme valeurs initiales des portes SPEC 4 (le registre/anneau les porte ensuite) : bande de sortie, spread minimal mesuré sur lignes held-out, ratio d'erreur vs constante. `requireIncumbentBeat` reste **off** (décision déjà documentée dans le code : un incumbent mort gèle la publication). |
| Pipeline train→valide→publie | `NeuralModelTrainer.kt` (543 lignes, `object NeuralModelTrainer` : `splitInBlocks`/`split80_20`, `inputNormalizationStats`, probes de vivacité) | La **protocole** (split par blocs pour labels épars, normalisation, probes un-axe) devient la spécification des portes du pipeline Rust (SPEC 2) ; le code Kotlin d'entraînement MLP est supprimé au L8 quand le Rust publie, le code des probes reste comme implémentation de référence des tests d'acceptation. |
| Schedule | `AimiSmbTrainingSchedule.kt` (228 lignes, `object AimiSmbTrainingSchedule`) | Intégralement : `TRAIN_INTERVAL_MS = 6 h`, `MIN_NEW_ROWS_TO_RETRAIN = 200`, `STALE_ATTEMPT_MS = 24 h`, `MIN_TRAINING_SAMPLES = 10`, `sanitizeTimestamp` (tolérance d'horloge 5 min), `shouldAttempt(...)` (ordre des portes : rate-limit → bootstrap → nouvelles lignes → stale), fichier d'état `smb_ml_training_state.json` (`STATE_FILE_NAME`) et son codec `Counters`. « Nouvelles lignes » se lit désormais sur la table (comptage DAO) au lieu du CSV. |
| Disjoncteur | `TrainingCircuitBreaker.kt` (54 lignes) | Intégralement : 3 échecs consécutifs → ouvert 6 h (`DEFAULT_MAX_FAILURES = 3`, `DEFAULT_COOLDOWN_MS = 6 h`), `countGateRejectionAsBreakerFailure(modelInService) = !modelInService`. |
| Résultat d'entraînement | `AimiSmbTrainingResult.kt` (`enum TrainingOutcome` : `TRAINED`, `SKIPPED_NOT_DUE`, `SKIPPED_NO_CSV`→renommé `SKIPPED_NO_SAMPLES` au L7, `REFUSED_HEADER`→`REFUSED_SCHEMA` au L7, `TOO_FEW_SAMPLES`, `REJECTED_BY_GATES`, `CIRCUIT_OPEN`, `ERROR` ; `data class TrainingResult`) | Repris ; les deux renommages sont les seuls changements (le corpus n'est plus un CSV). C'est la source du « dernier entraînement » et du code de raison de l'écran d'état (§2.2), complétée par les codes SPEC 4. |
| Store atomique | `AimiNeuralModelStore.kt` (62 lignes : save = tmp → rotation `.bak` → rename via `AimiStorage.replaceKeepingBackup` ; load = cible puis `.bak`, probe fini obligatoire ; delete = cible + `.bak` + `.tmp`) et sa façade `AimiSmbModelStore.kt` (`aimi_smb_model.json`) | Le **protocole** de publication atomique devient celui du registre SPEC 4 (écriture du registre JSON : même séquence tmp → bak → rename, même règle « un fichier illisible est sauté, jamais levé »). Les fichiers de poids JSON historiques (`aimi_smb_model.json`) sont remplacés par les artefacts au format neutre (SPEC 3) référencés par le registre ; `AimiSmbModelStore` est supprimé au L8. |
| Corpus/validation d'en-tête | `AimiSmbCorpus.kt` (137 lignes), `AimiCorpusPruner.kt` (276 lignes : `isBadDay` TIR < 65 %, fenêtre 00:05-00:10, `moveDay`) | `AimiSmbCorpus` : remplacé par les requêtes DAO SPEC 1 au L7 (supprimé). `AimiCorpusPruner` : la règle métier « un mauvais jour TIR sort du corpus » est **conservée** et réimplémentée comme suppression ciblée en table (par jour local) au L7 ; le code fichier est supprimé au L5 avec les CSV. |
| État dashboard | `AimiSmbDashboardSnapshot.kt` (19 lignes) | Repris et étendu pour l'écran d'état §2.2 (modèle actif, rôle, anneau). |

#### 1.6.2 Ce qui est débranché dans `DetermineBasalAIMI2`

Le hook actuel (vérifié) :

```kotlin
// neuralnetwork5(delta, shortAvgDelta, longAvgDelta, predictedSMB, profile): Float  (l. 12198)
//   finalRefinedSMB = calculateSMBFromModel()                       // inférence UAM TFLite fraîche
//   features = SmbRefinementFeatureSchema.buildRuntimeFeatures(...) // 21 features (10 base + 4 latentes + 3 mode + 3 causales + 1 trend)
//   AimiSmbTrainer.maybeTrainAsync(storage, externalDirPath, csvfilePath, …)
//   mlRefined = AimiSmbTrainer.refine(finalRefinedSMB, features, behaviorProfile)
//   if (mlRefined > predictedSMB && bg > 150 && delta > 5) return mlRefined
//   return 0.7f * mlRefined + 0.3f * predictedSMB                     // blend 70/30
// branché par : SmbInstructionExecutor.Hooks(refineSmb = { … -> neuralnetwork5(…) })  (l. 12826)
```

Définition cible : `neuralnetwork5` est **supprimée**. Le hook `refineSmb` est remplacé, ligne conceptuelle unique, par l'appel du §1.2.4 :

```kotlin
refineSmb = { baseline, _, _, _, _ -> refineSmbWithPlugin(baseline) }  // = baseline + clamp(refiner.refineDelta(champion, featuresV1)) ou baseline
```

où `featuresV1` est le `SmbFeatureVector` L0 construit aux mêmes endroits que le `SmbSampleDraft` (§1.1.2, même source de valeurs, construit une fois par tick). `maybeTrainAsync` sort du tick : son déclenchement devient l'affaire du scheduler du plugin (patron existant `AimiTrainingScheduler`/`aimiMlTrainingScheduler.schedule()` dans `OpenAPSAIMIPlugin.onStart`, l. 489, déjà utilisé pour les trainers basal/T3C) — le tick ne déclenche plus jamais un entraînement, même en fire-and-forget.

#### 1.6.3 Ce qui est supprimé

- Le **blend 70/30** (`alpha = 0.7f`) et le retour anticipé `mlRefined > predictedSMB && bg > 150 && delta > 5` : supprimés avec `neuralnetwork5`, sans remplaçant (interdits par le cadre : pas de blend).
- `AimiSmbTrainer.refine(...)` sous sa forme actuelle (qui prédit une dose absolue puis la ramène vers `predictedSmb`) : supprimée au L8 ; le clamp `correctionClamp` (`AimiSmbTrainer.correctionClamp` : `min(0.05f, predictedSmb * 0.25f)` modulé par `behaviorProfile.mlCorrectionFractionMultiplier()`) est repris comme **valeur initiale du cap** du §1.2.1, mais la modulation par profil comportemental sort du chemin V1 : en V1 le cap est la constante SPEC 4, sans multiplicateur (le multiplicateur réintroduirait une variation non spécifiée du cap ; il pourra revenir comme paramètre SPEC 4 post-V1).
- Les **boosts post-clamp** : tout rehaussement de dose appliqué après les caps terminaux au nom d'un modèle ou d'un score. **Rattachement (normatif) : leur correction/suppression appartient au lot baseline L6, pas au plugin.** La présente spec se borne à garantir qu'après L5+L6, rien en aval de `FinalizeAndCapSmb` ne modifie la dose au nom du ML : le port §1.2.1 n'a aucun appelant en aval des caps.

#### 1.6.4 Sort des entrées physio latentes du schéma de raffinement

Schéma réel : `SmbRefinementFeatureSchema.kt` (278 lignes, `INPUT_SIZE = 21` = 10 base + 4 latentes `mealProb, endogenousGlucoseDrive, circadianSiFactor, transientResistanceProb` + 3 mode `patientModeMealBias, patientModeProtectionBias, contextIntentConfidence` + 3 causales `causalMealConfidence, causalProtectiveConfidence, causalLearningQuality` + 1 `trendIndicator`), avec valeurs neutres de repli et filtres d'entraînement (`MIN_TRAINING_LEARNING_QUALITY = 0.40`, `shouldUseCsvRowForTraining`, flags de conflit).

Définition : **hors schéma V1.** Le schéma V1 (L0) ne contient que les features cœur standard AAPS. Les 10 entrées latentes/mode/causales et le `trendIndicator` ne sont ni dans le `SmbFeatureVector` V1, ni dans la table d'entraînement de la tête V1 en tant que features du modèle. Elles **reviendront post-V1 comme groupes de features du `ModelSpec` (SPEC 3)** — un groupe nommé, versionné, activable par modèle — et **pas comme une couche séparée** ni comme un schéma parallèle. `SmbRefinementFeatureSchema.kt` est conservé jusqu'au L5 (il porte encore l'en-tête CSV de la double écriture) puis supprimé au L8, son contenu utile (noms de groupes, valeurs neutres) étant versé à la définition des groupes post-V1 dans le ModelSpec. Les colonnes correspondantes déjà collectées dans les CSV historiques ne sont pas migrées (corpus V1 = table, alimentée à partir du L1/L7 et du bootstrap B0).

---

## 2. (b) Réglages et activation utilisateur

### 2.1 Les trois interrupteurs

Convention de nommage réelle des clés AIMI (vérifiée dans `core/keys/src/commonMain/kotlin/app/aaps/core/keys/BooleanKey.kt`) : entrée d'enum `OApsAIMI<Nom>` avec clé de stockage explicite, titre `KeysStrings.*`. Exemples réels :

- `OApsAIMIMLtraining("key_enable_ML_training", false, title = KeysStrings.pref_title_oaps_aimi_m_ltraining)` — interrupteur historique d'entraînement SMB, lu par `SmbInstructionExecutor` (cf. `docs/aimi-settings/aimi_keys_map.csv`).
- `OApsAIMISmbTrainingRelaxedFilter("aimi_smb_training_relaxed_filter", true, …)`.
- `OApsAIMIPkpdEnabled` (stockage et défaut portés par l'enum ; lu par `OpenAPSAIMIPlugin.invoke` et les chemins PKPD) et `OApsAIMIUnifiedReactivityEnabled` — patron des interrupteurs de learner.

Définitions (les trois clés sont **À CRÉER** dans `BooleanKey.kt`, avec leurs chaînes dans `KeysStrings`, et leurs entrées de manifeste §2.4) :

| # | Clé (enum / stockage) | Défaut | Position ON | Position OFF |
|---|---|---|---|---|
| 1 — Inférence | `OApsAIMIMlInference` / `"aimi_ml_inference"` | `false` | Le port §1.2.1 peut être appelé pour le CHAMPION et le CHALLENGER (shadow). Sans modèle prêt ou sans noyau : aucun effet (baseline). | Aucun appel au port, ni champion ni shadow. Le tick ne construit même pas le `SmbFeatureVector` d'inférence. Capture et entraînement inchangés. |
| 2 — Ajustement | `OApsAIMIMlAdjustment` / `"aimi_ml_adjustment"` | `false` | Le delta du CHAMPION est appliqué selon §1.2.4 (clampé, avant gardes et caps). Exige l'interrupteur 1 ON : 1 OFF ⇒ 2 sans effet. | Le CHAMPION est évalué en shadow seulement (si 1 ON) : delta calculé, journalisé, **jamais appliqué**. C'est l'état « shadow » de l'écran d'état. |
| 3 — Entraînement | `OApsAIMIMlTraining` / `"aimi_ml_training"` | `false` | Le scheduler du plugin peut lancer le pipeline Rust (SPEC 2) selon le schedule absorbé (§1.6.1) et publier dans le registre/anneau (SPEC 4). | Aucune tentative d'entraînement, aucune publication. Un modèle déjà publié reste utilisable par 1/2 (l'arrêt d'entraînement ne désinstalle pas un modèle). La capture continue (elle n'est pas de l'entraînement). |

Règles associées : l'ancienne clé `OApsAIMIMLtraining` est **retirée** au L8 (migration de préférence : sa valeur initialise `OApsAIMIMlTraining` à la première exécution du L8, puis la clé rejoint le mécanisme des clés retirées `core/keys/src/commonMain/kotlin/app/aaps/core/keys/AimiRetiredSettings.kt`). `OApsAIMISmbTrainingRelaxedFilter` et `DoubleKey.OApsAIMISmbTrainingMinQuality("aimi_smb_training_min_quality", 0.40, 0.30, 1.0)` restent lus par le pipeline tant que les filtres historiques s'appliquent (L7), puis sont retirés au L8 quand les filtres deviennent des paramètres SPEC 4 du pipeline Rust. Aucun autre réglage utilisateur nouveau en V1 : le cap, les portes et le schedule ne sont pas des préférences.

### 2.2 Écran d'état du modèle

Support réel : l'écran « Ce qu'AIMI a appris » — `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/compose/AimiLearnedScreen.kt` (`AimiLearnedScreen(loadLive: suspend () -> AimiLearnedLive)`, section `ModelsSection`) alimenté par `AimiLearnedLive` (`compose/AimiLearned.kt` : `smbModel: AimiSmbDashboardSnapshot?`, états `AimiModelState` = `UNKNOWN/NO_MODEL/FILE_NOT_LOADED/FILE_PRESENT/IN_USE/PAUSED`), rempli par le plugin (`OpenAPSAIMIPlugin`, l. 2162 : `smbModel = AimiSmbTrainer.dashboardSnapshot(...)`). La section SMB de cet écran devient l'écran d'état du modèle ; `AimiSmbDashboardSnapshot` est étendu en conséquence (À ÉTENDRE dans `aimi-learning`, retourné par le plugin comme aujourd'hui).

Contenu exact, champ par champ (chaque champ : libellé → source → valeur si absente) :

1. **Noyau Rust** → `RustKernel.loadState` → `Chargé (v<n>)` / `Indisponible : <cause courte>` ; bouton « Réessayer le chargement » visible seulement si indisponible (§1.3.4).
2. **Inférence** → interrupteur 1 → `Activée` / `Désactivée`.
3. **Mode** → interrupteurs 1+2 + présence d'un champion → `Ajustement actif` / `Shadow (évalue sans appliquer)` / `Baseline seule`.
4. **Modèle actif (champion)** → registre SPEC 4 → `modelId`, `modelVersion`, `formatVersion`, `sha256` (8 premiers caractères), date de publication ; `Aucun` si anneau vide.
5. **Anneau** → registre → les N=3 emplacements : pour chacun `modelId`, rôle (champion/challenger/ancien), date ; emplacement vide = `—`.
6. **Challenger / shadow** → registre + journal shadow → `modelId` du challenger ou `Aucun`, nombre de ticks shadow évalués, écart moyen |delta challenger − delta appliqué| sur la fenêtre SPEC 4.
7. **Dernier entraînement** → `TrainingResult` absorbé (§1.6.1) → date (`lastTrainedAtMs` / `lastAttemptAtMs`), issue (`TrainingOutcome`), effectifs (`totalRows`, `samplesAfterFilter`, `rowsRejectedByFilter`).
8. **Dernière décision de porte** → journal des portes SPEC 4 → date, décision (publié / rejeté / promu / rétrogradé) et **code de raison SPEC 4** verbatim (ex. le `gateDetail` historique « spread 0.021 < 0.050 » devient un code + détail SPEC 4).
9. **Couverture par contexte** → requêtes DAO SPEC 1 → pour chaque contexte défini par la SPEC 1 : nombre d'échantillons résolus, nombre en attente d'outcome, plus ancien échantillon ; total général.
10. **Capture** → compteurs §1.1.2 → échantillons en tampon, échecs d'insertion cumulés, capture suspendue (disjoncteur) oui/non.
11. **Bouton « Revenir au modèle précédent »** → agit sur l'anneau SPEC 4 : le champion courant est rétrogradé, le précédent redevient champion, sans réentraînement ; désactivé (grisé) si l'anneau n'a pas de précédent ; confirmation en une boîte de dialogue nommant les deux `modelId`.
12. **Bouton « Exporter le corpus »** → déclenche l'export §1.5.2 vers un fichier CSV partageable (même format), via le mécanisme de partage du package de support (`AimiSupportPackageExporter`) ; progression simple (spinner), aucune écriture sur le chemin du tick.

Aucun champ n'affiche de valeur de dose conseillée en temps réel : l'écran est un état de modèle, pas un second tableau de bord de boucle.

### 2.3 Parcours d'activation au premier lancement

Écrans dans l'ordre (parcours hébergé par l'écran §2.2, état « pas encore activé » ; chaque écran est quittable, le parcours reprend où il s'était arrêté) :

1. **Détection de l'historique.** Au premier `onStart()` avec le plugin présent : comptage DAO (historique BDD AAPS disponible pour le bootstrap SPEC 1 : nombre de ticks reconstructibles). Si zéro : parcours réduit — l'écran affiche « Pas d'historique à importer ; la collecte commence maintenant », shadow et activation suivront le cours normal. Aucun import lancé sans historique.
2. **Import B0 lancé avec progression.** Sur geste explicite « Importer l'historique » (jamais automatique, voir règle de consentement) : le bootstrap du lot L7 s'exécute hors tick, barre de progression (échantillons traités / total estimé), annulable ; l'annulation laisse la table dans l'état partiel cohérent (échantillons complets seulement).
3. **Rapport de couverture affiché.** À la fin de B0 : le tableau de couverture par contexte (même source que §2.2 champ 9), le nombre d'échantillons rejetés et pourquoi (schéma, outcome manquant), et la mention explicite qu'aucun modèle n'a encore été entraîné ni appliqué.
4. **Shadow annoncé.** L'écran propose « Activer l'évaluation en shadow » : pose l'interrupteur 1 ON, 2 OFF. Texte affiché : le modèle sera évalué à chaque tick et comparé, sans jamais modifier une dose. L'entraînement (interrupteur 3) est proposé sur le même écran, séparément, avec son propre geste.
5. **Activation proposée quand les critères SPEC 4 sont remplis.** Quand le registre contient un champion ayant franchi les portes SPEC 4 et la fenêtre shadow minimale SPEC 4 : l'écran affiche la proposition « Activer l'ajustement » avec le récapitulatif (modèle, version, fenêtre shadow, écart observé, cap ±min(0,05 U ; 25 %)). Le geste « Activer » pose l'interrupteur 2 ON. **Jamais d'activation automatique.**

**Règle de consentement (normative).** Automatique, sans geste : la capture d'échantillons (§1.1, ne change aucune dose), la lecture du registre, l'affichage de l'état. Exige un geste explicite, un par effet : lancer l'import B0 ; activer le shadow (interrupteur 1) ; activer l'entraînement (interrupteur 3) ; activer l'ajustement (interrupteur 2) ; revenir au modèle précédent (§2.2 champ 11) ; exporter le corpus. Aucun geste n'en entraîne un autre : activer le shadow n'active ni l'entraînement ni l'ajustement.

### 2.4 Où vivent les réglages

Manifest réel : `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/compose/AimiSettingsManifest.kt` (`internal object AimiSettingsManifest`, entrées `AimiSettingEntry(key, level, family, writers)`) ; les entrées ML actuelles y sont (l. 272-274 : `OApsAIMIMLtraining`, `OApsAIMISmbTrainingRelaxedFilter`, `OApsAIMISmbTrainingMinQuality`, famille `AimiBehaviorFamilyId.Autonomy`, niveau `EXPERT`, writer `USER`). Les écrans sont définis dans `compose/AimiSettingsPages.kt` et `compose/AimiSettingsScreens.kt`.

Ajout défini : trois entrées dans `AimiSettingsManifest.kt`, même famille `Autonomy`, niveau `EXPERT`, writer `USER`, pour `OApsAIMIMlInference`, `OApsAIMIMlAdjustment`, `OApsAIMIMlTraining` ; lignes correspondantes dans la page Expert/Autonomy existante de `AimiSettingsScreens.kt`, adjacentes aux lignes SMB training actuelles. Contrainte d'arbre à respecter : toute clé nouvelle casse `AimiSettingsManifestTest` tant que son entrée de manifeste n'existe pas (règle documentée dans le manifeste lui-même) — l'entrée fait donc partie du même commit que la clé. Tests à étendre : `plugins/aps/src/commonTest/kotlin/app/aaps/plugins/aps/openAPSAIMI/compose/AimiSettingsManifestTest.kt` et `AimiSettingsReachabilityTest.kt` (les trois interrupteurs doivent être atteignables depuis un écran, pas de `REACHABILITY_DEBT` nouveau).

---

## 3. (c) Ce qui reste inchangé — vérifié sur l'arbre

| Item | Verdict |
|---|---|
| Cœur déterministe et gardes souverains : `setTempBasal` avec `max_basal` dur | **Vérifié présent** — `DetermineBasalAIMI2.kt`, `fun setTempBasal(...)` (l. 10483) : `rate.coerceAtMost(profile.max_basal)` y compris en bypass (« même en bypass, on ne dépasse JAMAIS max_basal (hard cap) », l. 10713-10726). Inchangé : le ML ne touche pas le canal basal en V1. |
| maxIOB | **Vérifié présent** — `work.maxIob`, lu notamment dans `decideFinalizeAndCapSmb` (paramètre `maxIob`) et le gate « Effective-IOB release » (`resolveIobForGate`, l. 14996). Inchangé, appliqué après `refine` (§1.2.4). |
| LGS / seuils hypo | **Vérifié présent** — `HypoThresholdMath.computeHypoThreshold`, `trySafetyStart`, gardes LGS dans `FinalizeAndCapSmb.kt`. Inchangés. |
| Anti-whiplash basal | **Vérifié présent** — `DetermineBasalAIMI2.kt` l. 6694 : « Anti-whiplash : borne la HAUSSE de basale par tick (la baisse reste instantanée pour LGS) » (`slewLimitBasalUp`). Inchangé. |
| `FinalizeAndCapSmb` | **Vérifié présent** — `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/effects/FinalizeAndCapSmb.kt` (695 lignes, `decideFinalizeAndCapSmb`, l. 209). Reste le dernier mot sur toute dose SMB, y compris raffinée. |
| Interface `Pump` et drivers Dash / Medtrum | **Vérifié présent** — `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/pump/Pump.kt` (`interface Pump`) ; `pump/omnipod/dash/` (Dash) et `pump/medtrum/` présents à la racine. Aucun contact avec le plugin ML. |
| Sources CGM | **Vérifié présent** — `plugins/dexcom_oneplus/` (Dexcom ONE+/G7) et `plugins/libre3/` (Libre 3/3+) à la racine des plugins. Inchangées ; la capture ne lit que les valeurs déjà résolues par le tick. |
| Profils AAPS | **Vérifié présent** — `OapsProfileAimi` porté par `AimiInputSnapshot.profile` (`aimi-contracts`). Inchangés. |
| Learners à état : PKPD | **Vérifié présent** — `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/pkpd/` + clés `OApsAIMIPkpdEnabled` etc. Inchangés en V1. |
| `UnifiedReactivityLearner` | **Vérifié présent** — `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/learning/UnifiedReactivityLearner.kt`. Inchangé. |
| `NightGrowthResistanceLearner` | **Vérifié présent** — `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/NightGrowthResistanceLearner.kt`. Inchangé. |
| WCycle | **Vérifié présent** — `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/wcycle/` (`WCycleLearner.kt`, `WCycleFacade.kt`, …) + `di/WCycleModule.kt`. Inchangé. |
| Canaux basaux H et N en V1 | **Vérifié présent** — `DetermineBasalAIMI2.kt` l. 1449-1485 (canal H plancher 0,70 ; canal N plancher 0,80) et `basal/BasalChannelSafetyGuards.kt`. Le plugin ML V1 n'a **aucune** sortie basale : canaux inchangés par construction. Correctif de formulation : dans l'arbre, « H » et « N » sont des commentaires de canal au sein du chemin basal heuristique/neural existant, pas des types nommés — aucun code nouveau ne doit chercher un type `BasalChannelH/N` (introuvable). |
| Autodrive / Meal Advisor / TPO / Advisor | **Vérifiés présents** — `…/openAPSAIMI/autodrive/`, `…/advisor/meal/`, `…/tpo/`, `…/advisor/` (dont `AimiSupportPackageExporter`). Inchangés, **hors** la correction des boosts post-clamp qui relève du lot baseline L6 (§1.6.3), et hors le fournisseur d'export §1.5.2 qui est un ajout, pas une modification de comportement. |

---

## 4. (d) Découpage en lots implémentables

Ordre et dépendances (flèche = « exige ») :
`L0 → L1 → L2 → L4 → L5` ; `L6` avant `L4` pour l'application réelle (contrainte §L6) ; `L7` après `L1` (table) et avant `L8` ; `L3` parallèle à `L2`, consommé par `L4` ; `L8` après `L5 + L7` ; `L9` après `L8`.
Chaîne critique : **L0 → L1 → L6 → L2 → L4 → L5 → L8** ; L3 et L7 se placent en parallèle de L2/L4.

### L0 — Schéma de features écrit
- **Objectif :** figer le schéma de features cœur V1 (noms, ordre, unités, neutralisation des manquants) et le schéma d'échantillon correspondant.
- **Specs :** SPEC 1 (colonnes), SPEC 3 (groupes du ModelSpec), SPEC 5 §1.1.2/§1.2.1/§1.6.4.
- **Fichiers touchés :** document de schéma dans `plugins/aimi-learning/` (À CRÉER, `FEATURE_SCHEMA_V1.md`) ; constantes de noms dans `aimi-contracts` (À CRÉER, `SmbFeatureSchemaV1.kt` : `schemaId = "aimi-smb-core-v1"`, liste ordonnée, `featureCount`).
- **Terminé quand :** le schéma est revu contre les valeurs réellement disponibles dans `logDataMLToCsv` (chaque feature V1 a une source nommée dans `DetermineBasalAIMI2.kt`) ; test `SmbFeatureSchemaV1Test` (commonTest `aimi-contracts`) : ordre et cardinal figés, toute modification du schéma casse le test.
- **Dépendances :** aucune. Préalable à tout.

### L1 — Registre + contrats (`aimi-contracts`) + table d'échantillons (SPEC 1)
- **Objectif :** poser les types du seam, le registre JSON + anneau N=3, et la table BDD des échantillons.
- **Specs :** SPEC 1 (table + migration 36 → 37 + DAO), SPEC 4 (registre, anneau, codes de raison), SPEC 5 §1.1.2/§1.2.1/§1.2.2.
- **Fichiers touchés :** `plugins/aimi-contracts/…/AimiSmbRefiner.kt` (À CRÉER, §1.2.1), `AimiEngineTypes.kt` (`AimiModelBundle` étendu), `SmbFeatureSanitizer` (À CRÉER) ; `database/impl/src/commonMain/kotlin/app/aaps/database/AppDatabase.kt` (`DATABASE_VERSION` 36 → 37, entité + DAO SPEC 1), nouveau DAO/entité SPEC 1 dans `database/impl` ; registre dans `aimi-learning` (À CRÉER : `ModelRegistry.kt`, lecture/écriture atomique §1.6.1) ; capture : `SmbSampleBuffer.kt` + `SmbSampleWriter.kt` (À CRÉER) branchés dans `DetermineBasalAIMI2.kt` en **double écriture** (§1.5.1, écriture table seule en plus du CSV, aucune lecture).
- **Terminé quand :** migration testée (`database/impl` androidDeviceTest, patron `InMemoryDatabaseTest`) ; tests contrats (`AimiContractsTest` étendu : sérialisation `ModelRef`, `refineDelta` null-safety avec un fake) ; test d'intégration capture : un tick de rejeu produit exactement une entité résolue à +30 min, zéro I/O synchrone mesurée sur le chemin (test avec DAO qui lève en synchrone : le tick réussit quand même) ; échec d'insertion journalisé selon §1.1.2.
- **Dépendances :** L0.

### L2 — Runtime d'inférence : noyau Rust + port + repli
- **Objectif :** rendre `AimiSmbRefiner` réel sur Android et iOS, avec repli baseline propre en cas d'échec de chargement.
- **Specs :** SPEC 2 (noyau, hors entraînement), SPEC 3 (format neutre versionné : lecture + vérification de version), SPEC 5 §1.2.3/§1.3.
- **Fichiers touchés :** crate Rust (hors arbre Kotlin, livrable SPEC 2/3) ; `plugins/aimi-learning/build.gradle.kts` (artefacts natifs, cinterop) ; `RustKernel.android.kt`, `RustSmbRefiner.android.kt`, `RustSmbRefiner.ios.kt`, `nativeInterop/cinterop/aimikernel.def` (À CRÉER) ; `OpenAPSAIMIPlugin.kt` (initialisation §1.3.3 dans `onStart`) ; expect/actuals `aimiPlatformSmbRefiner()`.
- **Terminé quand :** ABI Android `arm64-v8a` + `armeabi-v7a` chargées sur device de CI ; XCFramework lié dans le build iOS ; tests : vecteurs de conformité SPEC 3 reproduits à la tolérance près sur les deux plateformes ; test de repli : `.so` renommé/absent ⇒ `loadState = FAILED`, ticks en baseline pure, **aucun retry** avant le prochain `onStart` (compté par test) ; vérification de version : artefact `kernelMinVersion` supérieur ⇒ modèle refusé, journal conforme §1.3.3.
- **Dépendances :** L1 (le port et `ModelRef`). L'entraînement Rust n'est pas dans ce lot (voir L8).

### L3 — Convertisseur UAM hors-ligne
- **Objectif :** convertir le modèle UAM TFLite historique en artefact au format neutre, **comme graine de conformité et référence de comparaison — pas comme modèle de production V1.**
- **Tranche (avec justification) :** le modèle converti **sert encore**, à deux titres seulement : (1) ses vecteurs d'entrée/sortie (corpus §1.4 ligne 11) sont la référence qui prouve que le convertisseur et le noyau Rust calculent juste ; (2) en L4, il est évalué **en shadow** comme challenger de référence pour comparer le futur modèle entraîné Rust à l'historique UAM. Il n'est **jamais promu champion** : la V1 entraîne sa tête sur la table SPEC 1 (données standard, labels dose délivrée), et servir en production un modèle converti d'une autre architecture, entraîné sur un autre corpus, contredirait le cadre « tête SMB cœur V1 ». Si le L4 montre que même son usage shadow n'apporte rien, il est abandonné au L5 avec le reste de la chaîne (§1.4 ligne 11).
- **Specs :** SPEC 3 (format), SPEC 5 §1.4.
- **Fichiers touchés :** outil hors-ligne (dossier `tools/` ou crate SPEC 2, hors produit) ; fixture de conformité dans `aimi-learning` commonTest.
- **Terminé quand :** le test d'acceptation du §1.4 ligne 11 passe (corpus `UamTfliteCorpus` reproduit dans la tolérance SPEC 3) ; l'artefact converti est enregistré dans le registre avec le rôle forcé `CHALLENGER` et un drapeau « non promouvable » vérifié par test.
- **Dépendances :** L2 (noyau pour exécuter l'artefact), corpus TFLite encore présent (donc **avant** L5).

### L4 — Shadow
- **Objectif :** évaluer champion-candidat et challenger à chaque tick sans jamais appliquer leur delta.
- **Specs :** SPEC 4 (fenêtre shadow, critères de promotion), SPEC 5 §1.2.4/§2.1 (interrupteur 1 ON, 2 OFF), §2.2 (champs shadow).
- **Fichiers touchés :** branchement shadow dans l'exécuteur SMB (à côté du hook `refineSmb`, journalisation des deltas dans le journal de décisions existant) ; écran d'état §2.2 (champs 1-10) ; clés §2.1 + manifeste §2.4.
- **Terminé quand :** test de non-interférence : sur le corpus de rejeu, les RT produits en shadow sont **bit-identiques** aux RT sans plugin (même dose, même raison hormis les lignes de journal shadow) ; compteurs shadow alimentés ; gate CI : aucune écriture du delta shadow dans un champ de dose (test statique sur le diff + test de rejeu).
- **Dépendances :** L1, L2, **L6** (voir contrainte ci-dessous), L3 pour le challenger de référence (le shadow du modèle entraîné n'exige pas L3, mais la comparaison historique oui).

### L5 — Bascule + retrait TFLite
- **Objectif :** appliquer `refine(baseline)` pour de vrai (interrupteur 2) et supprimer toute la chaîne TFLite et les écritures CSV du tick.
- **Specs :** SPEC 5 §1.4 (tableau exhaustif), §1.5.1/§1.5.3/§1.5.5, §1.6.2.
- **Fichiers touchés :** tout le tableau §1.4 ; `DetermineBasalAIMI2.kt` (suppression `neuralnetwork5`, `calculateSMBFromModel`, `logDataToCsv`, arrêt `flushWritableTrainingRows`) ; `plugins/aps/build.gradle.kts` (dépendances TFLite, tâche `copyBundledUamModel`, source sets `tfliteParity`/`tfliteJvm`, cinterop TFLite C) ; `AimiRetentionPolicy.kt` (§1.5.5) ; `AimiSupportPackageContent.kt` (fournisseur d'export §1.5.2 activé).
- **Terminé quand :** `grep -ri "tensorflow|tflite" plugins/ core/ app/` ne retourne que l'archive de conformité et l'historique documentaire ; builds Android + iOS verts sans les artefacts ; tests de rejeu : avec interrupteur 2 OFF, RT identiques au pré-L5 ; avec ON et modèle de test, delta appliqué ≤ cap et toujours en amont de `FinalizeAndCapSmb` ; tests TFLite supprimés retirés de la CI (aucun job ne référence `tfliteParity`).
- **Dépendances :** L4 vert, L6 livré, L3 terminé (le corpus doit avoir été consommé avant sa suppression).

### L6 — Baseline déterministe
- **Objectif :** fournir la baseline SMB déterministe, complète et souveraine, que `refine(baseline)` ajuste — y compris la correction des boosts post-clamp (§1.6.3).
- **Specs :** SPEC 5 §1.2.4/§1.6.3 ; hors SPEC 1-4 (lot baseline propre).
- **Fichiers touchés :** chemins SMB de `DetermineBasalAIMI2.kt` et `smb/SmbInstructionExecutor.kt`, `effects/FinalizeAndCapSmb.kt` (points de boost post-clamp, à inventorier au démarrage du lot).
- **Contrainte d'ordre exacte (normative) :** `refine(baseline)` n'a de sens que si `baseline` est la dose déterministe **finale avant gardes** — donc **L6 doit être livré avant que L4 puisse valider quoi que ce soit sur la voie d'application, et impérativement avant L5**. L4 peut démarrer avant L6 pour la journalisation brute, mais ses critères de promotion (SPEC 4) ne peuvent être ni mesurés ni déclarés remplis tant que la baseline de référence est celle d'avant L6 : tout shadow mesuré sur l'ancienne baseline est invalidé par la livraison de L6 et la fenêtre shadow repart de zéro. En pratique : **L6 en parallèle de L2/L3, jamais après L4.**
- **Terminé quand :** suite de rejeu baseline : RT reproductibles et documentés sans aucun ML installé ; inventaire des boosts post-clamp clos (chaque boost : supprimé, ou déplacé en amont des caps avec justification écrite) ; test : aucune mutation de `RT.units` après `decideFinalizeAndCapSmb` dans le chemin SMB (hors caps eux-mêmes).
- **Dépendances :** aucune dépendance dure ; ordonné par la contrainte ci-dessus.

### L7 — Bootstrap BDD (B0)
- **Objectif :** reconstruire l'historique d'échantillons depuis la BDD AAPS existante et alimenter la table SPEC 1 pour un premier entraînement sans attendre des semaines de collecte.
- **Specs :** SPEC 1 (reconstruction, contextes, couverture), SPEC 5 §2.3 (parcours, écrans 1-3).
- **Fichiers touchés :** `aimi-learning` (À CRÉER : `SmbBootstrap.kt`, lecture via les DAO existants de `database/impl` — résultats APS, glycémies, bolus — jamais via les CSV) ; parcours §2.3 dans l'écran §2.2.
- **Terminé quand :** sur une BDD de test représentative : couverture par contexte produite et affichée, échantillons importés = échantillons attendus (comptage de référence), outcomes résolus uniquement quand la glycémie +30 min existe réellement (aucun outcome fabriqué) ; test de parité double écriture (§1.5.1) vert sur 7 jours de rejeu ; import annulable sans ligne partielle (transaction par lot).
- **Dépendances :** L1 (table). Avant L8.

### L8 — Orchestration complète : entraînement Rust, registre, anneau, champion/challenger
- **Objectif :** fermer la boucle : le pipeline Rust entraîne sur la table, les portes SPEC 4 décident, le registre publie dans l'anneau N=3, le champion sert, le challenger shadow, la promotion/rétrogradation suit SPEC 4.
- **Specs :** SPEC 2 (pipeline d'entraînement Rust orchestré hors tick), SPEC 4 (portes, anneau, promotion), SPEC 5 §1.6 (absorption), §2.1 (interrupteur 3), §2.2 (champs 4-8, boutons 11-12).
- **Fichiers touchés :** `AimiSmbTrainer.kt` absorbé → `aimi-learning` (orchestration §1.6.1, corps d'entraînement remplacé par l'appel Rust) ; `AimiSmbTrainingSchedule.kt`, `TrainingCircuitBreaker.kt`, `AimiSmbTrainingResult.kt` déplacés ; suppression de `NeuralModelTrainer.kt` (corps Kotlin), `AimiSmbModelStore.kt`, `AimiSmbCorpus.kt`, `SmbRefinementFeatureSchema.kt` ; scheduler branché dans `OpenAPSAIMIPlugin.onStart` (patron l. 489) ; retrait des clés historiques (§2.1).
- **Terminé quand :** bout-en-bout sur device de test : collecte → entraînement → porte → publication atomique (crash-test pendant la publication : registre toujours lisible, ancien champion intact) → shadow challenger → promotion selon SPEC 4 → retour arrière §2.2 fonctionnel ; disjoncteur : 3 échecs ⇒ 6 h de pause, visible à l'écran ; aucun entraînement déclenché depuis le tick (test : `maybeTrainAsync` n'a plus d'appelant dans `DetermineBasalAIMI2.kt`).
- **Dépendances :** L5, L7. (Le pipeline Rust d'entraînement, SPEC 2, est livré **dans ce lot** côté intégration ; son développement peut courir en parallèle de L4/L5 contre la table du L1/L7.)

### L9 — Export Pebble int8
- **Objectif :** produire, depuis un modèle champion téléphone, l'artefact étudiant int8 distillé au format SPEC 3 pour l'inférence Pebble `no_std` (inférence seule sur la montre).
- **Specs :** SPEC 3 (profil d'export int8, contrats de format gelés V1), SPEC 5 §1.3 (même noyau, cible `no_std`).
- **Fichiers touchés :** outil d'export dans le pipeline SPEC 2 (hors tick) ; champ d'export dans le registre (hash de l'artefact int8 lié au `modelId` source) ; écran d'état : mention de l'artefact exporté (id + hash), aucun transfert BLE dans ce lot (le transport est un lot montre séparé, hors SPEC 5).
- **Terminé quand :** vecteurs de conformité SPEC 3 : l'étudiant int8 reproduit le champion dans la tolérance int8 définie par SPEC 3 sur le corpus de conformité ; taille et empreinte mémoire conformes au budget Pebble de SPEC 3 ; déterminisme : deux exports du même champion donnent le même hash.
- **Dépendances :** L8.

### Tableau de placement des specs

| Spec | Lot(s) qui l'implémentent |
|---|---|
| SPEC 1 (table, migration 36 → 37, DAO, contextes) | **L1** (table + capture), **L7** (bootstrap + couverture) |
| SPEC 2 (entraînement Rust + inférence Rust) | **L2** (inférence + noyau), **L8** (intégration de l'entraînement) |
| SPEC 3 (format neutre versionné) | **L0** (schéma/groupes), **L2** (lecture/vérification), **L3** (convertisseur), **L9** (profil int8) |
| SPEC 4 (registre, anneau, portes, promotion) | **L1** (registre), **L4** (shadow), **L8** (portes + anneau complets) |
| SPEC 5 (présente) | L1-L9 selon les sections référencées par lot |

---

## 5. Règles normatives consolidées (à recopier dans les revues de code)

1. Aucune I/O synchrone sur le chemin du tick pour la capture, l'inférence ou l'entraînement.
2. Le port d'inférence ne lève jamais ; `null` = baseline, sans journal d'erreur par tick (compteur seulement).
3. Un seul appel `refine` par tick, en amont des gardes et de `FinalizeAndCapSmb` ; jamais de réinvocation, jamais de blend, jamais de boost post-clamp au nom du ML.
4. Échec de chargement du noyau = baseline pure + état affiché + zéro retry avant le prochain `onStart()` ou un geste utilisateur.
5. Le tick ne déclenche aucun entraînement ; le scheduler du plugin est le seul déclencheur.
6. Aucune activation automatique : import B0, shadow, entraînement, ajustement et retour arrière exigent chacun un geste distinct.
7. La table est la seule source d'échantillons après L5 ; aucun repli CSV en cas d'échec BDD.
8. Le modèle converti UAM (L3) n'est jamais promouvable champion.

---

## 6. Points exigeant une décision de Math

Le cadre arrêté tranche presque tout. Restent, minimisés :

1. **Nom de stockage des trois clés.** La convention de l'arbre mélange `key_enable_ML_training` (ancien préfixe `key_…`) et `aimi_smb_training_relaxed_filter` (préfixe `aimi_…`). La spec a choisi `aimi_ml_inference` / `aimi_ml_adjustment` / `aimi_ml_training` (convention récente). À confirmer ou à aligner sur `key_…` — décision d'une ligne, à prendre avant L1/L4.
2. **Fenêtre et budget de l'export support (§1.5.2).** La spec fige « même budget que `AimiSupportCsvTail` » sans l'avoir mesuré en lignes/octets dans cette passe (le collecteur borne le tail, la valeur exacte est dans `AimiSupportCsvTail.kt`, non relevée ici). Math décide si le budget historique suffit pour l'usage diagnostic ou s'il faut un export corpus complet à la demande (bouton §2.2 champ 12) en plus du tail du package.
3. **Sort du multiplicateur comportemental du cap** (`behaviorProfile.mlCorrectionFractionMultiplier()`, §1.6.3) : **RÉSOLU (Math, 19 nov. 2026)** — retrait du chemin V1 confirmé. Motif : l'évaluabilité d'abord ; si la modulation fausse les mesures, on la retire, on évalue avec le cap constant de la SPEC 4, et on adapte le code ensuite si le besoin se démontre. Tout retour post-V1 sera un ajout explicite à la SPEC 4, pas un héritage silencieux du code actuel.

Aucun autre point n'est laissé ouvert : tout le reste découle du cadre arrêté ou des patrons vérifiés de l'arbre.

---

## 7. Hypothèses non vérifiées et chemins introuvables

1. **Tip non revérifiable :** l'arbre extrait `~/scratch-aimi-tip` ne contient pas de dépôt `.git` (`ls .git` : absent ; `git rev-parse` : « not a git repository »). La branche `kmp-aimi-migration-study` et le tip `dff1b419` sont donc pris de la consigne, non constatés. Tous les chemins et numéros de ligne, eux, sont constatés sur les fichiers présents.
2. **SPEC 1 à 4 absentes de l'arbre :** aucun fichier SPEC 1-4 trouvé sous `docs/`, `_docs/` ni dans le workspace livrable. Leurs contenus (colonnes exactes de la table et de l'entité `SmbSampleEntity`, nom exact du DAO — ici conventionnellement `SmbSampleDao` —, liste des contextes de couverture, codes de raison des portes, fenêtre shadow minimale, tolérances du format) sont consommés comme contrats externes. Si les noms réels de SPEC 1 diffèrent (`SmbSampleDao`, `SmbSampleEntity`, `SmbSampleDraft`), seuls ces identifiants changent dans la présente spec ; les points d'intégration sont inchangés.
3. **Rust : tout est à créer.** Aucun `Cargo.toml`, fichier `.rs`, `.so` ou XCFramework dans l'arbre. Les noms `libaimi_kernel.so`, `AimiKernel.xcframework`, `aimi_kernel_version()` et le dossier `jniLibs/` sont des définitions de la présente spec (et des SPEC 2/3), pas des constats.
4. **« Boosts post-clamp » non localisés précisément :** la recherche dans `DetermineBasalAIMI2.kt` montre des boosts basaux documentés (PKPD TBR boost l. 10694, avec commentaire notant qu'un boost après cap a déjà « rendu ce que le cap avait retiré ») mais l'inventaire exhaustif des boosts post-clamp sur la voie SMB n'a pas été fait dans cette passe ; il est explicitement la première tâche du lot L6. La spec ne nomme donc aucun boost SMB précis comme « à supprimer ».
5. **`AimiSupportCsvTail` budget non relevé :** le fichier existe (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAIMI/advisor/diag/AimiSupportCsvTail.kt`) et son rôle est vérifié via `AimiSupportPackageContent`, mais ses bornes numériques exactes n'ont pas été lues (voir décision §6.2).
6. **Canal basal « N » :** la lettre N est attestée par les commentaires du tick (plancher 0,80 du « learned N channel », l. 1449-1485) et par `BasalNeuralLearner`/`BasalMlTrainingCoordinator` ; il n'existe pas de type ou de fichier nommé pour les canaux H/N. La ligne correspondante du §(c) est donc un « vérifié par commentaire et comportement », pas par symbole.
7. **Point d'installation Android du DAO :** l'existence de `database/impl/src/androidMain/kotlin/app/aaps/database/di/AppDatabaseBuilder.kt` est vérifiée, mais le graphe Metro Android complet (où déclarer le `@Provides` du nouveau DAO côté app) n'a pas été lu en entier ; le L1 devra confirmer le conteneur exact — le patron iOS (`IosAimiPlatformBindings.kt`), lui, est lu et cité.
8. **Numéros de ligne** donnés pour `DetermineBasalAIMI2.kt` (15 344 lignes) et `OpenAPSAIMIPlugin.kt` : relevés sur l'arbre fourni ; ils dériveront dès les premiers lots — les ancres stables sont les noms de fonctions et de champs, cités partout à côté.
