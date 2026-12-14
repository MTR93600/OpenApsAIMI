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
| D7-9 | **Pas de nouvelle règle « pas » après le modèle.** La valeur du plugin traverse déjà `EffortActivityBelief` et toute la chaîne d'AIMI (§2.1 point 4). | 21 nov. |
| D7-10 | **Plus de pas ne fait jamais monter la dose** du modèle : pénalité à l'entraînement et porte de promotion obligatoire (§7.1). | 21 nov. |
| D7-11 | **Le modèle s'adapte aux données présentes** (§4.1). **Dormir, c'est 0 pas mesuré, un cas normal** : ce n'est pas une donnée manquante. | 21 nov. |
| D7-12 | **But final : supprimer `modelUAM.tflite`.** Le TFLite n'est qu'un repli provisoire. Une nouvelle règle ne doit pas ajouter de repli vers le TFLite quand le modèle peut répondre. | 21 nov. |
| D7-13 | **Âge du repas inconnu** : le modèle répond, avec la valeur neutre 120 (même valeur qu'à l'entraînement). Pas de repli TFLite. | 21 nov. |
| D7-14 | **On essaie de garder un modèle actif.** Sur une alerte (veto hypo en direct, empreinte fausse, sortie non finie), le modèle actif est arrêté et le registre **remet automatiquement le modèle précédent** de l'anneau, s'il en existe un valide. Le TFLite ne sert que s'il n'y en a aucun. Un modèle remis ainsi doit avoir déjà été activé par l'utilisateur et ne jamais avoir été arrêté par une action de sécurité. | 21 nov. |
| D7-15 | Choix validés le 21 nov. : marge de pénalité 0,0075 U ; durée d'entraînement acceptée en attendant une mesure sur 90 jours ; filtres SPEC 1 du corpus (trous CGM, BG hors 40–400, fenêtre perturbée) ; MAE strictement plus petite que le TFLite pour promouvoir ; veto hypo valeur = `min(valeur ; maxSMB) − TFLite` > 0,02 U sur un tick suivi d'une BG < 70 dans l'heure ; un nouveau modèle remplace un modèle « prêt ». | 21 nov. |
| D7-16 | **Ce qui coupe un régime** (SPEC 2 étape 2, cadre H-F). Un régime n'est coupé **que** par : (1) un vrai changement de profil de **10 % ou plus** sur l'ISF, l'IC ou la basale (`RegimeTimeline.PROFILE_CHANGE_RATIO`) ; (2) un changement d'**hôte** ou de **version de la formule de base**. **Un profil temporaire ne coupe pas le régime** (changement de profil avec une durée, pourcentage ou décalage horaire posé pour un temps) et il ne devient jamais le profil de référence : seuls les changements de profil **permanents** (sans durée) sont lus. **Un changement de modèle de pompe ne coupe pas le régime** : l'insuline peut venir d'une autre pompe. La basale d'un changement de profil effectif est celle que la pompe donne, arrondie au pas de la pompe ; quand une nouvelle pompe donne une autre basale pour le **même** changement de profil, AAPS écrit un second changement effectif (même `originalPsId`) : il est ignoré, il ne coupe pas le régime. Limite : un **nouveau** changement de profil fait après le changement de pompe est comparé comme un autre, avec la basale arrondie par la nouvelle pompe ; sur une très petite basale, l'arrondi seul peut dépasser 10 %. Les changements de **capteur, canule et réservoir** ne coupent pas le régime. Aujourd'hui, **seul le capteur exclut des lignes** : le filtre F10 (échauffement capteur) exclut les 30 min après un `SENSOR_STARTED` ou un `SENSOR_CHANGE`. Les changements de canule, d'insuline et de réservoir ne font que marquer la ligne (`PUMP_EVENT_NEAR`) : ils n'excluent rien. **Capteur pré-trempé** (ONE+, Libre 3) : règle décidée, l'heure qui compte comme changement de capteur est le **passage en production**, pas la pose. **Cette règle n'est pas encore appliquée** : le passage en production n'est enregistré nulle part où le corpus peut le lire (le `SENSOR_CHANGE` est daté à la pose), voir §8 question 5. | 22 nov. |
| D7-17 | **Les lignes d'un ancien régime cohérent ne sont plus jetées** (remplace l'exclusion de la SPEC 2 étape 2 et de H-F ; D7-16 reste la règle de ce qui coupe un régime). Le régime courant est celui de la ligne la plus récente. (1) Une ligne d'un ancien régime sert **seulement à l'apprentissage** : la validation et les 7 jours de contrôle de promotion viennent seulement du régime courant ; une ligne d'un ancien régime dans les 7 derniers jours n'est ni contrôlée ni apprise. (2) Les **6 h après chaque changement** restent exclues. (3) Un ancien régime est **cohérent** quand la moyenne sur 24 h de l'ISF, de l'IC et de la basale reste chacune entre **÷2 et ×2** de celle du profil courant (`RegimeTimeline.coherent`, `COHERENT_MEAN_RATIO`). Sinon, ou si un changement d'hôte ou de version de la formule de base le sépare du régime courant, ses lignes portent le marqueur `REGIME_INCOHERENT` (bit 2 de `markers`) et sont exclues ; elles comptent encore pour le lavage. (4) Les lignes d'anciens régimes font **au plus 50 %** de l'apprentissage, les plus anciennes partent en premier (`OLD_REGIME_CAP_PERCENT`). (5) S'il manque de la validation et qu'il y a des lignes d'anciens régimes, le noyau prend 1 bloc sur 4, puis 1 sur 3 au maximum (`MIN_VALIDATION_BLOCK_MODULO`), tant que l'apprentissage garde son minimum. Sans ancien régime, le découpage est exactement celui d'avant. Journal : `rows_regime_old_kept`, `rows_old_regime_train`, `rows_old_regime_capped_excluded`, `rows_old_regime_heldout_window_excluded`, `validation_block_modulo_used` ; `rows_regime_excluded` compte maintenant les lignes incohérentes. Cause : une modification ordinaire du profil faisait jeter plusieurs jours de lignes, et l’écran annonçait « assez » alors que le noyau refusait. `TrainingSplit` suit maintenant les étapes 2 et 8. | 10 déc. |
| D7-18 | **AIMI passe en mode RÉSIDUEL** (remplace le mode VALEUR des §2.1, §2.2, §4.1 et §7 pour AIMI ; le reste de la spec reste vrai pour l'historique). **Pourquoi.** Le label D7-3 est censuré des deux côtés : coupé à 0 alors que le SMB livré vaut presque toujours 0, et borné en haut par le maxSMB du tick, souvent plus petit que la sortie du TFLite. Mesuré hors ligne sur une base réelle (19 jours, validation croisée par jour entier) : sans signal, le noyau Rust finit en `NON_CONVERGENCE` (perte de validation au-dessus de la constante). Le label signé de la SPEC 6 sur les **mêmes 28 features** donne un modèle (`CANDIDAT_PRODUIT`) sur 4 graines sur 4. **Le label.** Celui de la SPEC 6 §4.3 : `y = (glycémie réelle à +30 min − prédiction à +30 min) / ISF utilisé`, en U, **signé** ; une ligne avec `|y| > 1,0 U` est exclue par le noyau (jamais bornée). Il ne lit que des champs bruts déjà stockés : les lignes AIMI écrites avant (en-tête VALUE) servent telles quelles. Filtres F1, F4, F5, F8, F10, F11 (pas F9 : sur une ligne AIMI il juge la sortie du TFLite). Corpus `aimi-uam-v1` + tête RESIDUAL (`AimiResidualCorpusBuilder`) ; `baselineFormulaVersion` reste 3, donc pas de coupure de régime. **La dose.** AIMI ne change pas : il demande toujours une valeur (`predictValue`). Le plugin compose : `B = clamp(TFLite ; 0 ; maxSMB)` ; `B = 0` ⇒ pas de réponse (le modèle ne crée jamais un SMB) ; `cap` = plafond stage 0 de la SPEC 6 (au plus 0,05 U et 25 % de `B`) × facteur de contexte (couverture des lignes AIMI) ; `valeur = clamp(B + clamp(r ; −cap ; cap) ; 0 ; maxSMB)`. Toutes les gardes d'AIMI s'appliquent ensuite (D7-7). L'ajustement appliqué se retrouve dans le corpus par `pluginValueU − B` (règle d'influence ML de la SPEC 6). **Promotion.** Celle de la SPEC 6 (`ResidualPromotionRule`) : 14 jours, 4 000 prédictions, erreurs du modèle au plus 0,95 × celles de la constante d'apprentissage, veto hypo avec l'excès `a(t)`, 7 jours entre deux promotions ; seul un geste de l'utilisateur rend un modèle actif. La comparaison avec le TFLite disparaît. **Registre.** Un registre AIMI écrit en mode VALEUR est **obsolète** : il se lit comme un registre vide (`ModelRegistryJson.decodeObsolete`), aucun modèle VALEUR n'est jamais servi, ses fichiers restent orphelins, et la première écriture remplace le fichier. Le code du mode VALEUR (corpus, label D7-3, chemin, évaluation, règle de promotion, plan d'entrée des pas) est retiré ; le noyau Rust garde la tête VALEUR, sans hôte. | 12 déc. |
| D7-19 | **Essai direct du modèle, choisi par l'utilisateur** (réglage EXPERT, désactivé par défaut). **Pourquoi.** Le veto hypo de D7-18 rejette un modèle au premier événement et efface son fichier, et il compare le modèle au TFLite brut alors que la dose réelle d'AIMI est le TFLite affiné par `neuralnetwork5` (70 % affinage + 30 % valeur d'avant). Un modèle pouvait donc être effacé le premier jour sans avoir été évalué, et sur une référence fausse. **Activation.** Dès qu'un modèle existe (SHADOW ou READY), l'utilisateur peut l'activer par un geste, avec un message d'avertissement, sans attendre les 14 jours de D7-18. **La dose.** Modèle actif en essai direct : `valeur = clamp(TFLite + r ; 0 ; maxSMB)`, sans le plafond stage 0 et **sans** l'affinage `neuralnetwork5` ; toutes les gardes d'AIMI s'appliquent ensuite (D7-7). **Référence.** La valeur « sans modèle » de toutes les comparaisons (excès avant une hypo, erreur, écran) est la valeur affinée TFLite + `neuralnetwork5`, enregistrée à chaque tick. **Arrêts automatiques sur faits réels** (retour à TFLite + `neuralnetwork5`, notification avec la raison, le modèle reste sur le téléphone et peut être réactivé) : glycémie < 54 mg/dL alors que le modèle a ajouté de l'insuline par rapport à la référence dans l'heure d'avant ; temps < 70 sur 24 h glissantes supérieur de plus de 2 points à la moyenne des 14 jours d'avant l'activation ; temps dans la cible de la journée inférieur de plus de 5 points à cette moyenne. **Pas d'effacement.** En essai direct, le veto hypo n'efface ni ne rejette un modèle : il est compté et affiché. L'évaluation silencieuse continue et l'écran montre chaque jour l'erreur du modèle face à la référence. Les seuils sont des garde-fous logiciels choisis par l'auteur pour son propre usage, pas des conseils médicaux. | 14 déc. |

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

### 4.1 Un modèle qui s'adapte aux données présentes (D7-11)

**Manquant ou zéro.** Une fenêtre vaut 0 quand une source de pas répond et ne compte aucun pas.
C'est le cas de la nuit : dormir donne 0 pas mesuré, avec `stepsAvailable = 1`. « Manquant »
(`stepsAvailable = 0`) veut dire qu'**aucune source** ne répond : pas de montre et pas de capteur
de pas du téléphone. État constaté dans le code le 21 nov. 2026 :

| Source | Fenêtre sans pas | Fenêtre sans source |
|---|---|---|
| Capteur du téléphone (Android) | 0 | null tant que le capteur n'a envoyé aucun événement depuis le démarrage de l'app |
| Montre (lignes en base) | null (aucune ligne) → on prend le téléphone, qui donne 0 | null |

Trou connu : si l'app redémarre la nuit, le téléphone reste « manquant » jusqu'au premier pas du
matin. Ce trou n'est pas corrigé dans la chaîne de dose (risque d'un capteur muet lu comme 0). Il
est seulement compté (taux de lignes manquantes, ci-dessous).

**Blocs de features.** Bloc `BASE` : features 1 à 20 et 28 (toujours gardé). Bloc `STEPS` :
features 21 à 27.

**Règle à l'entraînement** (une seule implémentation, dans `aimi-ml-train`, sur le corpus VALUE
après filtres) :

1. Présence = part des lignes avec `stepsAvailable = 1`. Une ligne de nuit à 0 pas compte comme
   présente.
2. Présence < **30 %** : le bloc `STEPS` est **masqué**. Les features 21 à 27 prennent leur
   valeur neutre sur toutes les lignes (`stepsAvailable` = 0). Le réseau garde ses 28 entrées : le
   format SPEC 3 ne change pas.
3. Sinon le bloc est gardé, et on note le **taux de lignes manquantes** = 1 − présence.
4. `TRAINING_META` porte, dans les octets réservés en queue de payload :
   - octet 125, masque des blocs : bit 0 = bloc `STEPS` masqué, bit 1 = bloc gardé et porte §7.1
     passée. Un modèle `VALUE` sur `aimi-uam-v1` a **exactement un** de ces deux bits, sinon le
     lecteur le refuse (un octet à 0 n'est donc jamais lu comme « gardé et contrôlé ») ;
   - octets 126–127, taux de lignes manquantes en ‰ (u16 LE), **arrondi vers le bas**, pour que
     « < 50 ‰ » veuille dire exactement « < 5 % ». Bloc masqué : 0.
5. Une ligne avec `stepsAvailable = 0` dont une fenêtre n'est pas neutre est incohérente : ses
   features 21 à 27 sont remises au neutre et comptées dans le journal.
6. **Une seule règle de disponibilité**, partout (hôte, capture, entraînement, appel) : les pas
   sont disponibles seulement si **les 6 fenêtres** sont connues (≥ 0). Six zéros mesurés la nuit
   = disponible. En mode montre, si la montre donne une réponse incomplète et le téléphone une
   réponse complète, on prend **toute** la réponse du téléphone. On ne mélange jamais les sources
   fenêtre par fenêtre.
7. Défense en profondeur : pour un modèle masqué, le noyau Rust met lui-même les features 21 à 27
   au neutre, quoi que lui passe l'appelant.

**Règle à l'appel** (côté Kotlin, fonction pure dans `aimi-learning`) :

- Bloc masqué : les features 21 à 27 sont mises au neutre quoi que dise la requête. Le modèle
  répond normalement.
- Bloc gardé, tick avec `stepsAvailable = 1` (y compris 0 pas la nuit) : le modèle répond.
- Bloc gardé, tick avec `stepsAvailable = 0` :
  - taux de manquants à l'entraînement **< 5 %** : le modèle n'a presque jamais vu ce cas, donc
    **repli TFLite** pour ce tick ;
  - sinon : le modèle répond (il a appris ce cas avec `stepsAvailable = 0`).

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
- **Décision du 22 nov. 2026 : le corpus VALUE d'AIMI vient de la capture en direct seulement.**
  Le bootstrap L7 écrit des lignes `RESIDUAL` (schéma d'avant la SPEC 7), que le corpus VALUE
  écarte (`NOT_VALUE_HEAD`), et la prédiction à +30 d'AIMI n'est pas dans la base (H6-1).
  L'import n'est donc pas proposé pour AIMI. L'écran d'import (SPEC 5 §2.3, écran 3) arrive avec
  l'entraînement `RESIDUAL` d'OpenAPS SMB, le seul mode que l'import peut nourrir.
- La carte d'état de l'hôte AIMI ne montre pas les compteurs du mode résiduel (ils comptent
  `inResidualCorpus = 1` et resteraient à zéro). Elle montre le nombre de lignes enregistrées et
  renvoie à la partie entraînement de la carte « AIMI model » (lignes avec label, minimum requis).
- La sortie est un fichier `.aimi` (§3), écrit par l'écrivain du noyau, et relu par le lecteur
  avant d'être enregistré.

### 7.1 Plus de pas, jamais plus de dose (D7-10)

Ne s'applique que si le bloc `STEPS` est gardé (§4.1).

- **Pénalité** à l'entraînement : pour chaque ligne avec `stepsAvailable = 1`, on augmente les pas
  (toutes les fenêtres ensemble, bornées à leur domaine) et on pénalise toute hausse de la sortie.
- **Porte obligatoire** sur la validation et le hold-out : pour chaque ligne avec
  `stepsAvailable = 1`, avec des pas augmentés (toutes les fenêtres ensemble, puis chaque fenêtre
  seule), la dose ne doit pas monter de plus de **0,01 U**. Une seule ligne qui dépasse = le
  modèle est refusé et n'est pas écrit. La porte s'ajoute à celles de la SPEC 2 et au veto hypo de
  la SPEC 4.
- La dose peut baisser quand les pas montent, mais la porte ne l'exige pas : c'est au label
  d'apprendre combien.

## 8. Questions encore ouvertes

0. **Repli après le TFLite (D7-12).** Aujourd'hui le modèle rend la main au TFLite dans quelques
   cas : glycémie hors 40–400, feature requise manquante, pas manquants alors que l'entraînement
   ne les a presque jamais vus manquants, aucun modèle valide. Quand le TFLite sera supprimé, que
   doit faire AIMI dans ces cas ? (Par exemple : `predictedSMB = 0` et la chaîne d'AIMI sans
   modèle.) À décider avant de retirer le TFLite.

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
5. **Heure du passage en production d'un capteur pré-trempé (D7-16).** Aujourd'hui ce passage
   n'est enregistré nulle part où le corpus peut le lire. Au passage en production, ONE+ et
   Libre 3 écrivent un `SENSOR_CHANGE` daté à la **pose** (début du pré-trempage), pour l'âge du
   capteur affiché. Le filtre F10 (échauffement capteur) et le marqueur « capteur proche » du
   corpus lisent ce `SENSOR_CHANGE` : pour un capteur pré-trempé, ils visent donc la pose et non
   le passage en production. Il faut une trace durable du passage (par exemple un événement de
   soin à part, ou une entrée du journal utilisateur) avant que le corpus puisse suivre D7-16 sur
   ce point.
