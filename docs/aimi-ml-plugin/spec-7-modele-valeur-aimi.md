# SPEC 7 — Plugin ML AIMI : le modèle qui remplace modelUAM.tflite

Auteur : MTRDIAB. Rédigée le 21 novembre 2026 à partir des décisions de l'auteur du 20 et du
21 novembre 2026. **La SPEC 7 l'emporte sur les SPEC 0 à 6 là où elles diffèrent.** Statut :
brouillon, à relire par l'auteur.

> Ce document décrit un logiciel de dosage d'insuline. Ce n'est pas un avis médical. Toute
> activation se fait par un geste explicite de l'utilisateur, après en avoir parlé avec son
> équipe soignante.

---

## 1. Décisions de l'auteur

| # | Décision | Date |
|---|---|---|
| D7-1 | Pour l'hôte **AIMI**, le plugin **produit la dose** que produit aujourd'hui `modelUAM.tflite` (`calculateSMBFromModel()` → `work.predictedSMB`). Ce n'est pas une petite correction de la dose finale. Le plugin **entraîne** ce modèle sur le téléphone, le **met à jour**, et écrit un **fichier modèle `.aimi`** (format SPEC 3) qui est ensuite appelé à chaque tick. | 21 nov. |
| D7-2 | `modelUAM.tflite` reste le **repli** tant qu'aucun modèle du plugin n'est promu et activé par l'utilisateur. | 21 nov. |
| D7-3 | **Label (mode valeur)** : `y = dose délivrée + (BG réelle à +30 − BG prédite à +30) / ISF utilisé`, borné à `[0 ; maxSMB du tick]`. | 21 nov. |
| D7-4 | Les **pas** entrent dans les features. Si la montre ne donne rien, on cherche les pas du **téléphone**. Un manque de données n'est jamais un « 0 pas » (voir §4). | 21 nov. |
| D7-5 | L'hôte **OpenAPS SMB** garde le mode **résiduel** de la SPEC 6 (±0,05 U au départ, rampe SPEC 4). | 21 nov. |
| D7-6 | **Signal repas** : un champ en plus dans le contrat et des colonnes en plus dans la table (base **37 → 38**). | 21 nov. |
| D7-7 | Question 1 du 20 nov., **option B avec règle écrite** : une valeur du plugin n'entre dans la dose **qu'en amont** de toutes les gardes et de tous les caps de l'hôte. Tout cap ajouté un jour en amont du point d'entrée doit être réappliqué au résultat du plugin. Cette règle est vérifiée en revue de code. | 21 nov. |
| D7-8 | Question 2 du 20 nov., **option B** : on ne restreint pas les sources AIMI. En mode valeur, le plugin touche exactement les chemins qui lisent `predictedSMB` aujourd'hui, comme le TFLite. | 21 nov. |

## 2. Deux modes dans un seul contrat

| Mode | Hôte V1 | Ce que rend le plugin | Où l'hôte l'utilise |
|---|---|---|---|
| `RESIDUAL` | OpenAPS SMB | un ajustement borné (SPEC 6) | avant `min(…, maxBolus)` |
| `VALUE` | AIMI | une dose SMB complète, en U | à la place de la sortie de `modelUAM.tflite` |

Le contrat `MlSmbAdjuster` (core:interfaces) reçoit une seconde fonction, `predictValue(request)`.
`reportFinal` est commun aux deux modes. Une seule implémentation du plugin sert les deux hôtes.

### 2.1 Le branchement AIMI en mode valeur

1. À chaque tick, l'hôte calcule **toujours** la sortie TFLite (repli et référence de l'évaluation
   silencieuse).
2. Il appelle `predictValue` **une seule fois par tick**. `calculateSMBFromModel()` est appelée
   plusieurs fois par tick, par exemple par `neuralnetwork5` : la réponse est donc gardée pour
   tout le tick. Dans la requête, `baselineSmbU` vaut la sortie TFLite.
3. Si la réponse est `ACTIVE`, finie et ≥ 0, l'hôte utilise `min(valeur ; maxSMB)` à la place de la
   sortie TFLite. Sinon, il garde la sortie TFLite. Une exception, un `null` ou une réponse
   `SHADOW` donnent exactement le comportement d'aujourd'hui.
4. La valeur traverse ensuite toute la chaîne d'AIMI sans changement : garde hypo et post-hypo,
   exécuteur, `FinalizeAndCapSmb`.
5. Le branchement du tour 2 dans `finalizeAndCapSMB` (`AimiMlTick.refineSmb`) est **retiré**.
6. `hostBaselineVersion` vaut **3** pour AIMI : la baseline est la sortie TFLite.

### 2.2 Évaluation silencieuse et promotion

- Tant qu'un modèle n'est pas promu, il répond en `SHADOW`. Sa valeur est enregistrée dans
  l'échantillon (colonne `pluginValueU`) mais n'est jamais utilisée.
- Promotion : sur au moins 14 jours et 4 000 prédictions (SPEC 6 §5 bis.2), l'erreur du modèle sur
  le label D7-3 doit être plus petite que celle du TFLite sur les mêmes ticks, et le veto hypo de
  la SPEC 4 doit passer. La promotion rend le modèle « prêt ». Seul un geste de l'utilisateur le
  rend « actif ».
- Interrupteur : `aimi_ml_aimi_inference` (convention SPEC 6, `AIMI_ML_<HÔTE>`).

## 3. Le fichier modèle

- Extension **`.aimi`**, format SPEC 3. Chemin :
  `Documents/AAPS/ml/aimi/<hostId>/<modelId>.aimi`.
- Registre JSON à côté (SPEC 4) : anneau des 3 derniers modèles, rôle (champion, challenger),
  état (shadow, prêt, actif), empreinte SHA-256.
- `TRAINING_META` porte le mode de la tête (`RESIDUAL` = 0, `VALUE` = 1), dans un octet réservé
  en queue de payload (SPEC 3 « extensibilité sans bump »). Un modèle `VALUE` appelé en mode
  `RESIDUAL`, ou l'inverse, est refusé par le lecteur.

## 4. Schéma de features `aimi-uam-v1` (mode valeur, AIMI)

Les features 1 à 20 sont celles de `aimi-smb-core-v1`, mêmes id, noms, unités, domaines et
valeurs neutres. On en ajoute 8 :

| id | nom | unité | domaine | neutre | requis |
|---|---|---|---|---|---|
| 21 | `steps5m` | STEPS (code 13) | 0 – 2 000 | 0 | non |
| 22 | `steps10m` | STEPS | 0 – 4 000 | 0 | non |
| 23 | `steps15m` | STEPS | 0 – 6 000 | 0 | non |
| 24 | `steps30m` | STEPS | 0 – 12 000 | 0 | non |
| 25 | `steps60m` | STEPS | 0 – 20 000 | 0 | non |
| 26 | `steps180m` | STEPS | 0 – 40 000 | 0 | non |
| 27 | `stepsAvailable` | NONE | 0 – 1 | 0 | **oui** |
| 28 | `mealSignalAgeMin` | MINUTES | 0 – 120 | 120 | non |

- **Pas manquants.** S'il n'y a de pas ni de la montre ni du téléphone, les features 21 à 26
  prennent leur valeur neutre et `stepsAvailable` vaut 0. Le réseau apprend ainsi qu'un 0 sans
  source ne veut pas dire « au repos ». Un vrai 0 mesuré a `stepsAvailable = 1`.
- **Source des pas** : celle d'AIMI aujourd'hui (montre, Health Connect, HealthKit), puis le
  capteur de pas du téléphone si la montre ne donne rien. L'ordre exact et les trous seront
  établis par une recherche dans le code avant le branchement.
- `mealSignalAgeMin` : minutes depuis le dernier signal repas (§5). Pas de signal dans les
  120 dernières minutes = 120.
- Groupe `CORE_V1` pour les 28 features. Nouveau code d'unité **STEPS = 13** (amendement SPEC 3).

## 5. Signal repas

AIMI ne demande pas de saisir les glucides, OpenAPS SMB si. Le signal repas couvre les deux cas :

| Type (`MlMealSignal`) | Source | Hôte |
|---|---|---|
| `CARBS` | glucides > 0 g saisis | les deux |
| `MEAL_MODE` | mode repas manuel AIMI (bfast, lunch, dinner, highcarb, meal, snack), avec son nom en tag | AIMI |
| `UAM_DETECTED` | détection d'un repas non annoncé par AIMI | AIMI |

- Un signal couvre les **120 minutes** qui suivent.
- Requête : `mealSignal: MlMealSignal?` et `mealSignalAgeMin: Int?` (le dernier signal des
  120 dernières minutes).
- Table (base 38) : `mealSignalKind`, `mealSignalTag` (nom du mode, ou null), `mealSignalAgeMin`.
- **« Hors repas »** (écran d'état, compteur des 15 doses) veut dire : aucun signal repas dans les
  120 minutes avant le tick.
- Une saisie de **0 g** n'est pas un signal repas, ni pour le contexte ni pour l'âge du dernier
  repas.

## 6. Colonnes ajoutées (migration 37 → 38)

`headMode` (RESIDUAL/VALUE), `pluginValueU` (nullable), `steps5m` … `steps180m` (nullable),
`stepsAvailable`, `mealSignalKind`, `mealSignalTag`, `mealSignalAgeMin`. Les lignes existantes
reçoivent `headMode = RESIDUAL`, et null ou 0 pour le reste (`stepsAvailable = 0`).

## 7. Entraînement (lot L8, Rust)

- `aimi-ml-train` suit le pipeline de la SPEC 2 avec le label D7-3 pour une tête `VALUE`.
- Le label est calculé côté Kotlin (pur, dans `aimi-learning`, testé) et passé dans le tampon du
  corpus. Le Rust ne le recalcule pas. C'est un écart à la SPEC 2 étape 5 : une seule
  implémentation de la formule.
- Une ligne sans glycémie réelle à +30, sans prédiction à +30, sans ISF ou sans dose délivrée n'a
  pas de label et n'entre pas dans le corpus.
- Le maxSMB du tick (borne du label D7-3) vient de la requête (`MlSmbRequest.maxSmbU`) et est
  stocké dans `maxSmbU`. AIMI envoie le plafond lu au premier appel du modèle, le même que celui
  du `min(valeur, maxSMB)` ; ce plafond est gardé pour tout le tick. OpenAPS SMB envoie null.
- Une ligne `headMode = VALUE` n'entre jamais dans le corpus résiduel (`inResidualCorpus = 0`) et
  n'est donc pas comptée comme « utilisable » par les compteurs du mode résiduel. **Le filtre du
  corpus VALUE est le travail du lot L8.**
- Conséquence connue : la plupart des lignes AIMI reconstruites depuis l'historique (L7) n'ont
  pas de prédiction à +30 (H6-1). Le corpus AIMI viendra donc surtout de la capture en direct.
- La sortie est un fichier `.aimi` (§3), écrit par l'écrivain du noyau, et relu par le lecteur
  avant d'être enregistré.

## 8. Questions encore ouvertes

1. Interface d'appel Rust (SPEC_NOTES.md §4) : les 4 changements de signature, le noyau sans état,
   et l'emplacement des `.so` (`:plugins:ml` recommandé). La liaison Kotlin (JNI, cinterop)
   attend cette réponse.
2. Repère de temps du +30 min : l'heure du tick (capture actuelle) ou l'heure de la mesure
   (SPEC 6 §3.2) ?
3. Vecteurs de conformité : synthétiques seulement, ou synthétiques plus un jeu privé ?
4. Glucides négatifs : AAPS remplit `MealData.lastCarbTime` avec toute saisie dont la quantité
   n'est pas 0 (`IobCobCalculatorPlugin`). Une saisie **négative** (correction d'une saisie
   précédente) donne donc un signal `CARBS`, pour les deux hôtes. Le calcul d'AAPS n'est pas
   changé pour le plugin. Faut-il ignorer ces saisies (et comment, sans toucher au calcul d'AAPS) ?
