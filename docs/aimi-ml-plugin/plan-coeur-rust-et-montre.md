# Plan : cœur AIMI en Rust et boucle sur montre (Pebble Time 2)

Date : 26/11/2026. Branche de travail : `kmp-aimi-PluginLM-rust`.
État : **brouillon, à valider par l'auteur étape par étape.**

Ce document est un plan technique pour contributeurs. Ce n'est pas un avis médical.
Une boucle sur montre pour un enfant demande une revue clinique et une revue juridique
avant tout essai sur un enfant. Les chiffres de sécurité cités ici sont des points de
départ à fixer par l'auteur et par les relecteurs qualifiés.

## 1. But

1. Un seul cœur de décision AIMI, écrit en Rust `no_std`, utilisé par Android, iOS et la montre.
2. Sur la montre : pilote capteur (Dexcom ONE+ / G7), pilote pompe (Medtrum), cœur AIMI,
   modèle `.aimi`, journal de décision.
3. Le journal de la montre revient sur le téléphone avec toutes les variables
   d'entraînement, sans rupture de séquence dans le corpus.

Pourquoi un seul cœur : le label d'entraînement est
`delivered + (outcomeBg30 − predBg30) / sensUsed`, borné à `[0, maxSmbU]`. Si la montre
calcule `predBg30`, `sensUsed` ou `maxSmbU` autrement que le téléphone, le label change
de sens sans que rien ne le signale. Avec le même code, la montre écrit sous la même
identité d'hôte et la séquence continue.

## 2. Ce que la mesure a montré (26/11/2026)

Mesure en lecture seule, par trois agents. Les comptes sont approchés.

### 2.1 Taille du chemin de dose

| Périmètre | Lignes brutes | Code réel estimé |
|---|---|---|
| Cœur minimum (options coupées, sécurités gardées) | ~48 000 | 22 000 à 28 000 |
| Cœur par défaut (réglages d'usine) | ~66 000 | 32 000 à 40 000 |
| Chemin complet (tout activé) | ~82 000 | 42 000 à 52 000 |
| Code partagé en amont (glycémie, IOB, profil, contraintes, TDD, TIR) | ~5 500 | — |

Incertitude principale : les couches physio qui tournent à chaque tick sans clé
(`PhysiologicalPhaseClassifier`, `PhysioLatentStateBuilder`) changent-elles la dose quand
RBT est coupé ? Si oui, le cœur minimum grossit d'environ 3 000 lignes. À vérifier à
l'étape 2.

### 2.2 Distance à une fonction pure

`determine_basal` a 17 arguments, mais lit beaucoup plus :

| Hors des arguments | Nombre approché |
|---|---|
| Clés de préférence lues | 247 au moins |
| Sites d'appel à la base pendant le tick | 60, dont 5 écritures |
| Lectures d'horloge | plus de 300 |
| Services injectés | 45 + 55 |
| Variables gardées entre deux ticks | ~420 dans ~90 fichiers |
| Clés de préférence écrites pendant le tick | 14, plus TPO |
| Fichiers d'apprentissage et d'état | 14 |

Conséquences :
- la mémoire du moteur n'a pas de format et se perd en grande partie au redémarrage ;
- l'enregistreur de parité capture les arguments seulement, donc un tick enregistré ne
  peut pas être rejoué hors du téléphone ;
- le texte `reason` dépend de la langue de l'appareil et n'est pas une sortie stable.

### 2.3 Points numériques

- Quatre règles d'arrondi coexistent (`aimiMathRoundToLong`, `kotlin.math.round`,
  `roundToInt`, `formatFixedHalfAway`). Aucune n'est l'arrondi par défaut de Rust.
- Le cœur mélange Float et Double.
- `exp`, `ln`, `pow`, `acos` peuvent différer au dernier bit entre JVM, Kotlin/Native et
  la crate `libm`.
- Environ 50 divisions entières à vérifier.
- Le fuseau horaire n'est pas une entrée.
- État caché : filtre global `accelFiltered`, horloge lue dans
  `AdvancedPredictionEngine`, raccourci base de données dans `calculateVariableIsf`.

### 2.4 Ce qui existe et se réutilise

- `aimi-contracts`, `aimi-engine`, `aimi-testkit` : squelette « instantané → moteur → comparaison ».
- `AimiParityCaptureBuilder`, `ParityDoseTrace` (doubles en bits bruts), `firstParityDivergence`.
- `AimiConfigValues` : instantané typé de 102 clés.
- Chaîne de build Rust : `plugins/ml/build.gradle.kts` (3 ABI Android, iOS, Xcode).
- `rust/aimi-ml/aimi-ml-core` : déjà `no_std`, 5,7 ko de code sur Cortex-M33.
- Paquets déjà presque purs : `safety`, `basal`, `smb`, `risk`, `autodrive`, `recursive`,
  `patient`, `pkpd`, `release`, `prediction`, `scenario` (15 fichiers seulement y touchent
  aux préférences, au stockage ou à la base).

### 2.5 La montre

- Pebble Time 2 : SiFli SF32LB52J, Armv8-M avec FPU, 512 Kio de RAM, 32 Mio de flash.
- PebbleOS : Apache-2.0, Rust accepté dans l'arbre, flash par l'app téléphone, deux
  emplacements firmware et un firmware de secours.
- Le code doit être un service du firmware (pas d'API BLE pour les apps).
- Précédent : le fork OpenMinimed tient téléphone + pompe sur la Time 2, en lecture seule,
  la montre étant périphérique. Le rôle central et le troisième lien restent à prouver.

## 3. Principes

1. **Purifier en Kotlin d'abord, porter ensuite.** On ne porte que du code déjà pur et
   déjà rejouable.
2. **Égalité au bit près, pas de tolérance.** Une tolérance cache les erreurs de logique.
3. **Chaque tranche suit le même cycle** : porter → vecteurs de référence → ombre sur le
   téléphone → porte d'égalité → bascule (Kotlin appelle Rust) → suppression du Kotlin.
4. **Rust remplace Kotlin, il ne vit pas à côté.** Deux implémentations dérivent.
5. **Aucune donnée de santé dans le dépôt.** Les ticks capturés sur un vrai téléphone
   restent hors du dépôt. Le dépôt ne contient que des vecteurs synthétiques.
6. **La montre ne dose pas avant la fin des paliers en lecture seule.**
7. **Un seul build gradle à la fois, suite CI complète avant chaque commit**, comme le
   demande `CLAUDE.md`.

## 4. Vue d'ensemble

Trois pistes. La piste C (cœur) est le chemin critique. La piste M (montre) démarre à
l'arrivée de la montre et avance en parallèle. La piste D (données) rejoint les deux.

```
C0 fondations ─ C1 oracle ─ C2 purification ─ C3 tranches Rust T1..T7
                                   │                 │
M0 montre ─ M1 Rust embarqué ─ M2 BLE ─ M3 capteur ─ M4 pompe ─ M5 stockage ─ M7 dose
                                                       │
                                   D1 format ─ D2 ingestion ─ D3 passage du jeton
```

## 5. Piste C : le cœur

### C0. Fondations (avant l'arrivée de la montre)

| # | Travail | Livrable | Critère de sortie |
|---|---|---|---|
| C0.1 | Créer les crates dans `rust/aimi-ml` : `aimi-num` (arithmétique), `aimi-dose-core` (décision), toutes deux `no_std`, sans `unsafe` | squelette + tests vides | `cargo test` vert |
| C0.2 | Cibles `thumbv8m.main-none-eabi` et `thumbv7em-none-eabi` ; vérifier le désaccord `eabi` / `eabihf` dans la doc PebbleOS | build embarqué des crates | les crates compilent pour la cible de la montre |
| C0.3 | CI : `cargo test`, `cargo clippy`, build embarqué | étape de workflow | CI verte |
| C0.4 | Charte numérique dans `aimi-num` : les quatre arrondis, conversions Float/Double, `clamp` sans panique, pas de contraction FMA, liste des fonctions `libm` autorisées (`exp`, `sqrt`, `log`, `pow`, `acos`) | crate + document court | tests unitaires verts |
| C0.5 | Test croisé des primitives : mêmes entrées sur JVM, Kotlin/Native (simulateur iOS) et Rust, comparaison des bits | rapport des divergences | liste connue des fonctions qui divergent |
| C0.6 | Schéma unique des structures d'échange (entrée, réglages, état, sortie) : octets, petit-boutiste, offsets fixes, versionné. Le code Kotlin et le code Rust sont générés ou vérifiés depuis ce schéma | fichier de schéma + test de parité | un aller-retour Kotlin → octets → Rust → octets → Kotlin est identique |

Règle proposée pour C0.5 : si une fonction diverge entre JVM et `libm`, la façade
mathématique Kotlin du chemin de dose appelle l'implémentation Rust par le FFI. La
référence devient `libm` partout. **Décision de l'auteur** (cela change des derniers
bits sur le téléphone).

### C1. L'oracle : un tick rejouable

But : pouvoir rejouer un tick capturé, hors du téléphone, et retrouver la même décision.

| # | Travail | Critère de sortie |
|---|---|---|
| C1.1 | Enveloppe d'enregistrement des préférences : chaque clé lue pendant le tick est notée avec sa valeur | la liste réelle des clés lues est connue, par scénario |
| C1.2 | Enveloppe d'enregistrement des lectures en base et des calculateurs (`tddCalculator`, `tirCalculator`, `iobCobCalculator`, `persistenceLayer`) | chaque lecture du tick est dans la capture |
| C1.3 | Horloge et fuseau : toutes les lectures du tick sont notées | idem |
| C1.4 | État porté : instantané des variables gardées entre deux ticks, avant et après le tick | idem |
| C1.5 | Sortie complète : les 49 champs de `RT`, les écritures de préférences, les écritures en base | idem |
| C1.6 | Rejoueur JVM : relance `determine_basal` Kotlin avec les lectures enregistrées | **Porte G1 : 100 % des ticks capturés rejoués à l'identique, Kotlin contre Kotlin** |
| C1.7 | Jeu de ticks : capture sur le téléphone de l'auteur, gardée hors dépôt ; scénarios synthétiques dans le dépôt | au moins les 9 scénarios de `ParityAndroidFixture` + un jeu réel de plusieurs jours |

G1 prouve que la capture est complète. Tant que G1 n'est pas atteinte, chaque écart
montre une lecture cachée, et c'est exactement la liste de travail de C2.

La capture reste derrière la clé EXPERT existante. Elle ne change aucune dose.

### C2. Purification du Kotlin

But : `determine_basal` devient
`(entrées, réglages, état) → (décision, nouvel état, effets)`. Travail sans changement
de comportement, validé par G1 à chaque commit.

| # | Travail | Remarque |
|---|---|---|
| C2.1 | Une seule horloge de tick et un fuseau, passés en entrée | supprime ~300 lectures |
| C2.2 | Un instantané de réglages lu une fois au début du tick (étendre `AimiConfigValues` de 102 clés à toutes les clés lues) | la liste vient de C1.1 |
| C2.3 | Les écritures de préférences du tick deviennent des « effets » en sortie, appliqués par la coque après le tick | 14 clés + TPO |
| C2.4 | Les lectures en base deviennent un « paquet d'historique » préparé par la coque avant le tick | bolus, basaux temporaires, notes, événements, pas, fréquence cardiaque, TIR, TDD, glucides |
| C2.5 | L'état porté devient une seule structure versionnée, sérialisable | remplace ~420 variables dispersées |
| C2.6 | La décision est séparée du texte : le cœur rend des codes de raison, la coque construit le texte traduit | le texte reste en Kotlin |
| C2.7 | Les lignes de télémétrie (CSV, JSONL) deviennent des enregistrements en sortie | écrits par la coque |
| C2.8 | Défauts de déterminisme : `accelFiltered`, horloge de `AdvancedPredictionEngine`, raccourci base de `calculateVariableIsf`, itération de `HashMap` | chacun dans un commit à part |
| C2.9 | Les apprentissages lus dans le tick (`UnifiedReactivityLearner`, `BasalLearner`, PK/PD) deviennent des « paramètres lents » en entrée, avec une date de calcul | prépare la montre |

Ordre : étage par étage, dans l'ordre d'exécution du tick (préfixe, signal, post-hypo,
planification, repas, moteur). Un étage par commit.

**Porte G2** : le rejoueur passe avec tous les services remplacés par des bouchons qui
lèvent une erreur ; suite CI complète verte ; tests du simulateur iOS verts ; l'auteur a
fait tourner le build sur son téléphone.

**Décision de l'auteur en C2.5** : faut-il persister l'état porté à chaque tick ?
Aujourd'hui il se perd au redémarrage. Le persister change le comportement après un
redémarrage. Proposition : le persister, avec un âge maximal au-delà duquel on repart
d'un état neutre, et mesurer l'effet avant d'activer.

### C3. Tranches Rust

Chaque tranche suit le cycle du principe 3. L'ombre tourne sur le téléphone à chaque
tick ; les divergences sont comptées et montrées sur l'écran d'état du plugin ML.

**Porte d'une tranche (proposition, à fixer par l'auteur)** : zéro divergence sur le
jeu de rejeu, puis zéro divergence en ombre pendant 14 jours sur Android et sur iOS.

| Tranche | Contenu | Taille Kotlin | Dépend de |
|---|---|---|---|
| **T1** grandeurs du label | `MaxSmbLadder`, `valueCapU`, `ValueLabel` ; deltas et bande duraISF ; courbe d'insuline, IOB bolus, basal et étendu, tableau de 48 points ; sélecteur `predBg30` et `AdvancedPredictionEngine.predictCurves` ; parties pures de l'ISF (`WorkingIsf.finalize`, `IsfFusion`, `IsfBlender`, `IsfAdjustmentEngine`) | ~2 000 | C2 pour ces paquets |
| **T2** sécurités obligatoires | arrêt sur glycémie absente ou périmée, seuil hypo et LGS, `HypoGuard`, `AimiHypoSmbSafety`, garde hypo prédictive, `finalizeAndCapSMB`, porte maxIOB, `SmbSwitchGate`, maintien sûr, `setTempBasal`, bornes de la pompe | ~5 000 | T1 |
| **T3** décision SMB | appel du modèle (noyau ML déjà en Rust), `SmbInstructionExecutor`, insulinReq et microbolus | ~2 500 | T2 |
| **T4** basal | `BasalDecisionEngine`, `DynamicBasalController`, planification du basal | ~3 000 | T2 |
| **T5** ISF complet et scénarios | chaîne complète de `sensUsed`, `ScenarioProjectionEngine`, autorité de prédiction | ~5 000 | T1, C2.8 |
| **T6** sous-systèmes actifs par défaut | Autodrive V3, RBT, Harmonia et état patient, libération hyper, plafond TPO (sans le LLM), physio du tick | ~15 000 | T3, T4, T5 |
| **T7** sous-systèmes coupés par défaut | contexte, trajectoire, wcycle, NGR, autres | ~8 000 | T6 |

En T1, `sensUsed` est une **entrée** : sa chaîne dépend de l'histoire du processus et
ne peut pas être refaite à l'identique avant C2.8 et T5.

Jalon « montre capable de doser » : **T1 + T2 + T3 + T4**. Avec T1 + T2 seulement, la
montre peut faire l'arrêt sur seuil bas, pas de SMB.

Règles de bascule :
- dès qu'une tranche est basculée, le build échoue si le noyau Rust est absent (plus
  d'archive de remplacement pour le chemin de dose) ;
- une tranche basculée garde le Kotlin en ombre inverse pendant une version, puis le
  Kotlin est supprimé ;
- AIMI continue d'évoluer : tout changement d'un paquet déjà basculé se fait en Rust
  seulement ; tout changement d'un paquet en cours de portage se fait dans les deux.

**Décision de l'auteur pour T6 et T7** : un sous-système qui a besoin du téléphone
(LLM, plateforme santé) reçoit ses résultats comme paramètres lents. Que fait la montre
quand un paramètre lent est périmé ? Proposition : la fonction concernée devient neutre,
c'est visible sur la montre et noté dans le journal ; si la fonction est une sécurité,
la montre passe en maintien sûr.

## 6. Piste M : la montre

Démarre à l'arrivée de la montre. M0 et M1 peuvent être préparés avant (clone, build,
QEMU).

| # | Travail | Critère de sortie |
|---|---|---|
| **M0** prise en main | noter la version du firmware d'origine ; compiler le firmware non modifié ; le flasher par l'app ; tester le retour au firmware d'origine et le firmware de secours ; confirmer qu'aucune signature n'est exigée ; autonomie de référence sur 48 h | on sait flasher et revenir en arrière sans risque |
| **M1** Rust embarqué | lier une bibliothèque statique Rust dans le firmware ; exécuter les vecteurs de `aimi-ml-core` puis ceux de T1 sur la montre ; comparer les bits ; mesurer temps, pile, tas | bits identiques au téléphone ; coût mesuré |
| **M2** BLE | rôle central avec le téléphone connecté ; puis trois liens avec des pairs de test (émulateur de capteur, émulateur de pompe) ; sécurité par lien ; mode Stand-By neutralisé pour le service ; RAM et autonomie sur 24 h | **Porte GM2 : trois liens stables 24 h**, sinon l'architecture change (téléphone connecté seulement pour la synchro) |
| **M3** capteur ONE+ / G7 | pilote Rust sans entrée-sortie ; tests sur Mac contre les vecteurs Kotlin (`FakeOnePlusGatt`) ; règles de reconnexion de `OnePlusBleSessionCyclePolicy` gardées ; puis vrai capteur dans l'emplacement montre ; temps de l'appairage EC-JPAKE ; glycémie au cadran, alarmes locales, journal | 7 jours de lecture sans trou anormal |
| **M4** pompe Medtrum | émulateur Medtrum en Rust d'abord (vecteurs de `MedtrumSessionTest`) ; pilote Rust ; lecture d'état seule sur un vrai patch, après passage par `MedtrumHandover` | lecture d'état stable ; vérifier que le basal temporaire expire seul sur le patch |
| **M5** stockage et temps | journal écrit avant l'envoi de chaque ordre, avec somme de contrôle ; état du moteur en deux copies avec remplacement atomique ; règle d'heure fiable (comparaison avec la pompe et le capteur) ; chien de garde | tests de coupure de courant passés |
| **M6** synchro | voir piste D | — |
| **M7** dose, par paliers | 1) contre les émulateurs ; 2) arrêt seul sur seuil bas ; 3) SMB plafonné ; adulte volontaire d'abord | chaque palier validé par l'auteur ; revue clinique avant tout enfant |
| **M8** cadran et menus (demande de l'auteur, 09/12/2026) | cadran : glycémie, tendance, insuline active, état de la boucle, âge de la donnée ; menus pour vivre sans le téléphone : lancer et arrêter un mode (repas, sport, arrêt), arrêter la boucle, voir pompe et capteur, acquitter une alarme. Un mode lancé sur la montre est la même note que sur le téléphone (entrée `AimiTherapyNotes` du tick) et revient au téléphone par la piste D. Les plafonds restent en lecture seule (invariant 4). La lecture seule peut commencer dès M3 ; les actions qui changent la dose attendent M7. | à définir avec l'auteur : liste des actions permises à un enfant, confirmation de chaque action, verrou parental ; revue clinique avant tout enfant |

**M4, tranche P1, faite le 10/12/2026.** Crate `rust/aimi-ml/medtrum-core` : CRC8, `key_gen`,
`simple_decrypt`, découpage des paquets sortants, réassemblage des paquets entrants. `no_std`,
sans allocation, sans dépendance, sans `unsafe`. Preuve : 1724 lignes partagées dans
`pump/medtrum/src/commonTest/vectors/medtrum_core_p1.txt`, égales en Rust, en Kotlin sur la
JVM, sur le test hôte Android et sur le simulateur iOS (réécriture avec
`MEDTRUM_VECTORS_WRITE=1`, numéros de série synthétiques seulement). Taille : 3,1 Ko de code
pour `thumbv8m.main-none-eabi` ; RAM : 251 octets pour une commande en cours d'envoi, 255 pour
un message en cours de lecture. Le crate se construit pour les cibles de la montre et il est
dans `rust-ci.yml`. Jamais exécuté sur la montre, jamais contre une pompe ni un émulateur. Le
comportement Kotlin est copié tel quel, y compris l'octet de taille lu comme un nombre signé et
les résultats négatifs de `simpleDecrypt`.

**M4, tranches P2 à P4, faites le 11/12/2026.** Même crate : les 19 commandes que le pilote
Kotlin envoie (encodeur de commande et décodeur de réponse), l'état de la pompe (notification et
synchronisation) et les enregistrements (bolus, basal, total du jour). Trois commandes que le
pilote n'envoie jamais ne sont pas portées. Preuve : quatre fichiers de vecteurs partagés,
18 301 lignes de cas, comparés en Rust et en Kotlin sur la JVM, le test hôte Android et le
simulateur iOS ; toutes les données de test sont synthétiques. Là où Kotlin lève une exception,
Rust rend une erreur. `kotlin.math.round` arrondit le demi au pair : porté à la main, sans libm.
Reste hors du crate : l'état, la session, l'horloge (tranche P5 et suivantes).

L'API est faite pour être difficile à mal utiliser, après deux revues indépendantes :

- les encodeurs de dose prennent des pas (0,05 U), et la conversion depuis les unités est un
  appel séparé et visible, qui refuse « pas un nombre », tout négatif et trop grand ;
- refusés aussi : un bolus de zéro pas, un basal temporaire de 0 minute, un profil basal mal
  formé, un plafond horaire ou journalier de la pompe à 0 ; un débit temporaire de 0 U/h reste
  permis, c'est un geste de sécurité ;
- aucun plafond de dose dans ce crate : les plafonds sont le travail de la couche de sécurité de
  la montre (P8), à faire relire par l'équipe soignante ;
- une commande ne se copie pas ; une réponse ne se décode qu'avec la valeur rendue avec sa
  commande (code d'opération vérifié), et seulement si elle est complète et que ses sommes de
  contrôle sont bonnes.

Reporté à la tranche session : lier une réponse à sa commande par le numéro de séquence (à
vérifier d'abord sur l'émulateur : Kotlin ne le regarde pas), typer les valeurs décodées,
vérifier sur l'émulateur le nombre d'entrées d'un profil et les durées d'un basal temporaire.
Le crate n'a jamais parlé à une pompe ni à un émulateur.

**M4, tranche P5, faite le 11/12/2026.** Même crate : l'état de la pompe (`State`), le passage
de relais (`Handover`) et le compteur de commandes d'un lien (`Link`). Tout est pur : pas
d'entrée-sortie, pas d'horloge lue, pas de rappel. L'heure entre en argument. Ce que Kotlin fait
par un rappel ou écrit dans son journal d'erreurs sort comme une liste d'effets (bolus mis à
jour, basal pour l'historique, nouveau patch, identifiant de patch qui ne correspond pas). Ce
que Kotlin reçoit d'un rappel entre en argument (durée du basal temporaire, « faut-il
synchroniser la suspension »). Une notification et la réponse de synchronisation sont lues et
rangées en un seul appel sur l'état, avec son propre identifiant de patch, sur 4 octets comme
Kotlin le garde après l'activation : un état lu ailleurs ne peut pas être rangé.

Preuve : un cinquième fichier de vecteurs, `medtrum_core_p5.txt`, 7 682 lignes de cas, soit
25 983 avec les quatre premiers. 5 119 lignes sont des pas de scénarios : les vraies classes
Kotlin jouées l'une après l'autre sur un vrai `MedtrumSessionState`, avec une horloge fixée, un
faux historique et un faux journal ; chaque ligne donne le résultat du pas, ce que Kotlin a dit
à l'application et chaque valeur de l'état qui a changé. 1 636 lignes donnent le débit d'un
profil à une minute du jour (tableaux mal formés compris), 906 le compteur du lien avec ses
paquets, 21 des valeurs de passage de relais que Kotlin accepte et que le crate ne prend pas.
Le fichier est comparé en Rust et en Kotlin sur la JVM, le test hôte Android et le simulateur
iOS ; toutes les données sont synthétiques. Côté Rust le crate a 86 tests. Vingt règles du code
Rust ont été cassées à la main, une par une : dix-neuf font échouer le test des vecteurs P5, la
vingtième ne change aucun résultat (l'octet de compte d'un profil lu sans signe).

Une seule règle n'est pas jouée depuis le code Kotlin mais recopiée dans le générateur : le
compteur `(n + 1) % 256`, qui vit dans les transports Android et iOS, hors de portée d'un test
partagé. Le comportement Kotlin est copié tel quel. Là où Kotlin lève une exception, Rust rend
une erreur ; pour une notification ou une synchronisation il ne garde alors que l'octet d'état
de la pompe (11 lignes du fichier). Le crate est plus strict que Kotlin sur un point du passage
de relais : un dernier bolus qui n'est pas un nombre, négatif ou infini est refusé.

L'API ferme plusieurs mauvais usages : un accusé de réception, la réponse d'un profil basal et
celle d'un basal temporaire ne se fabriquent pas à la main et ont chacun leur type ; la réponse
du fuseau horaire porte le décalage envoyé. Fermé aussi, le même jour : plus aucune réponse ni
aucun statut ne s'écrit ou ne se modifie à la main hors du crate (arrêt du patch, heure,
autorisation, type d'appareil, activation, basal, enregistrements d'historique, champs d'un
statut). Leurs champs ne sont plus publics ; chaque valeur se lit par une fonction du même nom.
Ce que l'état range vient donc d'un message vérifié, lu avec la valeur `Expected` de sa
commande. Restent ouverts pour la tranche session : une même
réponse peut être lue et rangée deux fois (la réponse « attendre » oblige à relire avec la même
valeur), le profil donné avec la réponse d'activation n'est pas lié à la commande envoyée, la
durée du basal temporaire peut rester à 0 si l'appelant oublie le second appel, `done` du bolus
n'a pas d'écrivain au départ d'un bolus et ne doit servir de garde à rien, et le compteur du
lien est une aide, pas un verrou (deux liens pour une connexion restent possibles).

Reste hors du crate : la session (quelle commande, quand), les reprises, les délais, la
vérification de l'octet de séquence d'une réponse (à voir d'abord sur l'émulateur), l'horloge,
et le format dans lequel le passage de relais voyage du téléphone à la montre. Le crate n'a
toujours jamais parlé à une pompe ni à un émulateur, et rien ne l'utilise.

**M4, tranche P6, faite le 11/12/2026.** Nouveau crate `rust/aimi-ml/medtrum-emu` : un
émulateur de patch Medtrum, pour les tests seulement. C'est une machine à états pure : un test
lui donne les paquets qu'un pilote écrit et fait avancer le temps, elle rend les paquets et les
notifications qu'un patch enverrait, chacun avec son instant. Pas d'horloge, pas de fil, pas de
hasard : les mêmes appels donnent les mêmes octets. Il utilise `std`, ne dépend que de
`medtrum-core`, aucun crate ne dépend de lui, et la construction pour les cibles de la montre
ne le nomme pas (il ne se compile d'ailleurs pas sans `std`).

**Ce n'est pas un patch et il n'a jamais été comparé à un patch.** Chaque règle du code porte
une marque : `SEEN` (un vecteur ou un test du pilote Kotlin montre un patch qui le fait, 18
règles), `DRIVER` (le pilote Kotlin s'appuie dessus, 20 règles), `GUESS` (plausible, rien ne le
montre, 51 règles : les codes d'erreur, les refus, tout ce que le patch fait de lui-même dans le
temps, et les hypothèses « gentilles » : ce qui tourne continue lien coupé, une réponse arrive
tout de suite et entière, l'historique n'a que trois sortes d'enregistrements, le numéro de
séquence ne reboucle pas). Le README du crate les liste toutes, et un test vérifie que le code
et le README disent la même chose. En particulier : **l'émulateur termine seul un basal
temporaire (règle G06), mais c'est un modèle. Cela ne prouve rien sur un vrai patch : la
vérification demandée par la ligne M4 reste à faire sur un vrai patch.**

Le piège d'un codec partagé est évité par construction : `medtrum-core` ne sait que construire
une commande et lire une réponse, l'émulateur lit donc les commandes et écrit les réponses, les
statuts et les enregistrements avec son propre code, écrit une seconde fois à partir des classes
Kotlin. Viennent de `medtrum-core` : la somme de contrôle, la clé d'autorisation, les listes des
codes d'opération et des états, le code « attendre » et l'origine de l'horloge, déjà prouvés par
les fichiers P1 et P2. Une seule règle de comportement existait des deux côtés (quels états
sont « suspendus par le patch ») : l'émulateur l'écrit une seconde fois et un test compare les
deux pour chaque état.

Preuve : un fichier de transcriptions, `pump/medtrum/src/commonTest/vectors/medtrum_emu_p6.txt`,
1 398 lignes, 21 scénarios. Côté Rust, le cœur du pilote (`Link`, `State`, les commandes,
`ReadData`) parle à l'émulateur et chaque paquet est noté. Côté Kotlin, le test
`MedtrumEmuTranscriptTest` rejoue le fichier dans le vrai `MedtrumSession`. Ce qui est comparé
des deux côtés : les 253 paquets écrits par le pilote, le résultat de chacun des 114 appels,
les 16 enregistrements d'historique lus (champ par champ), et, à 57 points de contrôle, les
valeurs nommées de l'état du pilote contre ce que le patch émulé contient : 250 valeurs, dont
90 sont le même contrôle de 5 valeurs après l'activation par laquelle 18 scénarios commencent.
Ce qui n'est pas comparé côté Kotlin : ce que l'état de la session ne garde pas (l'insuline
déjà donnée par un basal, les réglages du patch, la réponse du type d'appareil), le paramètre
d'alarme, l'heure rendue par le patch, et l'état entre deux points. Vert sur la JVM, le test
hôte Android et le simulateur iOS. Le fichier montre donc que le cœur Rust, la session Kotlin et
l'émulateur s'accordent sur ces points ; il ne montre rien sur un vrai patch.

Pendant qu'un appel de la session attend une réponse, le test Kotlin lui remet les lignes du
fichier à leur instant, en temps virtuel : une notification arrivée pendant l'attente d'une
réponse perdue lui parvient pendant cette attente, comme côté Rust (16 lignes remises ainsi ;
sans cela le scénario de la réponse en retard échoue, ce qui a été vérifié par une exécution).
Les durées d'attente (30, 60 et 120 secondes, 20 secondes sans progression d'un bolus, la durée
d'un bolus) sont recopiées à la main dans le pilote de test Rust ; le rejeu ne les vérifie pas.

Scénarios du fichier : appairage, amorçage et activation ; réglage de l'heure et du fuseau ;
bolus jusqu'au bout ; bolus arrêté ; basal temporaire qui finit seul, remplacé, annulé ;
changement de profil ; alarme, suspension par le patch et reprise ; lecture des enregistrements
après une coupure ; arrêt du patch ; arrêt d'un patch amorcé jamais activé ; réponse
« attendre » ; réponse en retard ; accusé de bolus perdu ; **reconnexion pendant qu'un bolus
tourne encore** (le statut dit « pas fini » avec la quantité donnée, puis le bolus va au bout) ;
écriture perdue ; somme de contrôle fausse ; lien coupé au milieu d'une réponse ; notification
au milieu d'une réponse ; notification répétée ; mauvais jeton.

Côté Rust le crate a 47 tests : 32 tests de scénarios (13 jouent les 21 scénarios du fichier
avec des contrôles de sens en plus, 19 ne sont joués que par Rust : lien perdu au milieu d'un
bolus, réponse perdue, patch hors de portée, connexion qui échoue une fois, tous les refus,
arrêt pendant « éjection », profil envoyé sur un basal temporaire, les trois sortes de
suspension, défaut pendant un bolus, réservoir vide, profil sur une journée, alarme, les deux
formes de l'octet de séquence, historique plein), 4 tests sans panique (paquets et pas de temps
au hasard, plus les plus grands pas de temps et durées : aucun dépassement, et tout appel se
termine), 2 sur le fichier, 1 sur les marques et 8 tests unitaires. Le pilote de test compare
aussi, à chaque fois, ce que l'émulateur envoie avec ce que le patch émulé contient, lu par les
lecteurs de `medtrum-core` : chaque champ de chaque réponse de synchronisation, de chaque
enregistrement lu, et de chaque notification qui est la dernière de son instant.

Règles cassées à la main, une par une, en ne lançant que les tests unitaires et de scénarios,
sans le test du fichier (donc chaque échec est un échec de sens, pas une différence d'octets
avec le fichier figé) : 48, toutes prises. 46 font échouer un test de scénario ; les deux autres
(l'index du premier paquet d'une réponse longue, et une commande à moitié reçue qui avalerait
la suivante) sont prises par un test unitaire du découpage. Parmi ces 48 : les 28 qu'une relecture
indépendante avait trouvées sans test de sens (13 que rien ne voyait, 15 que seul le fichier
figé voyait). 26 échouent maintenant sur un test de sens ; les 2 autres étaient du code mort
(l'heure de suspension remise à zéro à la reprise, le dernier bolus remis à zéro au départ d'un
bolus) et ont été retirées du code.

L'octet de séquence d'une réponse : les vecteurs des tests Kotlin portent 0 pour une
autorisation, 3 pour une synchronisation, 4 pour un fuseau horaire, et de 5 à 19 pour les
commandes d'après la poignée de main. Cela colle avec un patch qui renvoie le numéro de la
commande (première commande 0, synchronisation en quatrième, fuseau en cinquième, rien sous 5
ensuite), mais ce n'est pas une preuve : aucun vecteur ne tient une commande avec sa réponse, et
ces vecteurs portent des valeurs choisies à la main. L'émulateur renvoie donc le numéro (règle
G34), avec un réglage pour ne pas le faire, et la vérification de cet octet dans le pilote
attend une capture sur un vrai patch.

**M4, tranche P6, mise à jour du 12/12/2026 : les traces de terrain.** Les chiffres et
plusieurs affirmations des paragraphes du 11/12 ci-dessus sont remplacés par ce qui suit.
Des journaux du pilote Android, pris sur un téléphone, contiennent les octets bruts échangés
avec de vrais patchs : 21 journaux, 68 liens, 568 commandes, 566 réponses, 327 notifications,
142 enregistrements. **Ces journaux sont privés et ne sont pas dans le dépôt, et rien n'en
vient : aucun octet, aucun numéro de série, aucun identifiant de patch, aucune heure, aucune
dose.** Seules des règles en ont été tirées (un masque de champs, une longueur, un code, un
ordre, un rythme) avec le nombre de fois où chacune a été vue. Toutes les valeurs du crate, de
ses tests et du fichier de transcriptions restent inventées.

Nouvelle classe de marque, `FIELD` : vu dans ces journaux, avec le compte entre crochets. Le
code porte maintenant 18 règles `SEEN`, 20 `DRIVER`, 23 `FIELD` et 49 `GUESS` ; 10 anciens
numéros sont retirés et ne sont pas réutilisés (4 hypothèses confirmées, 5 contredites, et
une règle `DRIVER`, le rythme d'un bolus, remplacée par une mesure). Les
limites d'une règle `FIELD`, écrites dans le README : 3 bases de pompe d'un seul type
d'appareil, 12 patchs, trois versions d'un même micrologiciel, deux états seulement (« actif »
et « occlusion »), 9 codes d'opération seulement (ni amorçage, ni activation, ni arrêt du patch,
ni suspension, ni reprise, ni annulation de bolus, ni profil, ni heure, ni fuseau, ni alarme
effacée), uniquement le pilote Android en face, aucune commande de plus d'un paquet, aucune
réponse « attendre », un seul code d'erreur, et plusieurs comptes petits (2 occlusions, 3
basals temporaires finis seuls, 2 coupures à l'heure pleine). Tout ce que les journaux ne
contiennent pas reste `GUESS`, et le texte de la règle le dit.

Ce que les journaux confirment : une réponse porte le code d'opération et l'octet de séquence
de sa commande (566 sur 566), le pilote compte à partir de 0 sur chaque lien ; le dernier octet
d'une réponse longue est la somme de contrôle de toute la réponse, calculée avec l'octet
d'index pris à 0 (209 sur 209) ; la progression d'un bolus vient tous les 2 pas ; **un basal
temporaire de 30 minutes finit seul à l'heure dite et le basal du profil repart (3 cas, un par
version)**. Trois cas d'une seule durée et d'un seul état ne valent pas pour toutes les durées
et tous les états : la vérification demandée par la ligne M4 est avancée, pas close.

Ce que les journaux contredisent, et que le modèle suit maintenant : un basal en cours n'a pas
d'enregistrement, son enregistrement est écrit quand il finit et le basal suivant est annoncé
avec ce même numéro ; la réponse à un bolus annonce le numéro que son enregistrement aura ;
l'historique contient aussi des enregistrements de sortes 3 (alarme), 10 et 12 ; les longueurs
des enregistrements et de la réponse d'autorisation dépendent de la version (réglage
`Config::firmware`, les tests passent sur les trois) ; les notifications arrivent sans
abonnement, un statut arrive dès le début d'un lien, parfois avant l'autorisation, puis une
notification toutes les 8 secondes et une à chaque minute de l'horloge du patch ; une
notification avec le champ de stockage suit une commande de basal ; une réponse arrive un
instant après sa commande, certaines réponses d'enregistrement sont lentes et arrivent paquet
par paquet, et une notification peut tomber entre deux paquets (c'est maintenant le
comportement normal, `Timing::Field` ; l'ancien comportement « gentil » reste disponible,
`Timing::Quiet`) ; à une occlusion aucun basal « arrêt » ne démarre, et le défaut est annoncé
dans une notification dont le champ basal fait UN octet ; le seul code d'erreur vu est 8 ; le
basal du profil est coupé à l'heure pleine ; l'âge du patch a environ 300 secondes d'avance.

**Trois sortes de lignes nouvelles dans le fichier.** Cette tranche ne change ni
`medtrum-core` ni le code Kotlin de production. L'émulateur envoie les formes des journaux
aussi là où les lecteurs du pilote ne les prennent pas, et le fichier porte alors : `differs
nom=<patch>/<pilote>` (une valeur avec ce que le patch émulé contient et ce que le pilote
contient), `refused` (une notification que le lecteur a refusée) et `passed` (un
enregistrement sur lequel le lecteur est passé). Les deux côtés, Rust et Kotlin, doivent
s'accorder sur ces lignes comme sur les autres. L'émulateur calcule la somme de contrôle de
toute une réponse selon la règle des journaux, et un test montre que `medtrum-core` lit ces
réponses.

Preuve mise à jour : le fichier `medtrum_emu_p6.txt` a 3 809 lignes et 30 scénarios. Comparé
des deux côtés : 393 paquets écrits, le résultat de 174 appels, 35 enregistrements lus champ
par champ, 10 enregistrements sur lesquels les deux lecteurs passent, 3 notifications que les
deux lecteurs refusent, 371 valeurs d'état en 91 points (dont 135 sont le même contrôle de 5
valeurs après l'activation par laquelle 27 scénarios commencent), et 32 différences attendues
en 9 points. Scénarios nouveaux : occlusion pendant un basal temporaire, avec le code 8 du patch dans
l'état de défaut ; basal temporaire qui finit seul
lien ouvert, et lien coupé ; coupure du basal à l'heure pleine ; fin de bolus annoncée sans le
champ de stockage ; statut avant l'autorisation ; notification régulière entre deux paquets
d'une réponse, sans interrupteur de panne ; enregistrements de sortes 3, 10 et 12 dans une
lecture d'historique ; enregistrements de l'ancienne et de la nouvelle version.

Côté Rust le crate a 66 tests : 50 tests de scénarios (21 jouent les 30 scénarios du fichier,
29 ne sont joués que par Rust), 4 tests sans panique (maintenant avec les trois versions, les
deux rythmes et les deux fins de bolus tirés au hasard), 2 sur le fichier, 1 sur les marques et
9 tests unitaires. Règles cassées à la main, une par une, sans le test du fichier (donc chaque
échec est un échec de sens) : 92, toutes prises, dont 47 nouvelles pour les règles tirées des
journaux (numérotation de l'historique, réponse du bolus, longueurs par version, rythmes,
notifications de début de lien et régulières, forme du défaut, code 8, coupure à l'heure
pleine, avance de l'âge). 76 font d'abord échouer un test de scénario, 16 un test unitaire.

Ce qui reste une hypothèse, et quel journal la lèverait : un changement de patch complet
(amorçage, activation, arrêt) ; une suspension par le patch et sa reprise ; un bolus annulé ;
un changement de profil, d'heure ou de fuseau ; une alarme effacée ; un défaut autre que
l'occlusion (réservoir vide, patch expiré) ; un bolus pendant que le lien est coupé ; un lien
de plus de 255 commandes ; un journal du pilote iOS ou d'un autre type d'appareil.

Reste ouvert : la session (tranche P7), qui reprendra l'émulateur et ses pannes pour « bolus
incertain = compté » et « pas de renvoi de bolus avant relecture de l'état » ; la couche de
sécurité des doses (P8) ; et, sur un vrai patch en lecture seule, chaque règle `GUESS`, d'abord
la fin d'un basal temporaire, l'enregistrement d'un basal encore en cours (règle G02), la
réponse à un arrêt avant l'activation (règle G41) et l'octet de séquence. L'émulateur ne compte
pas l'insuline contre les plafonds horaire et journalier du patch : un test demande la
suspension. À 65 535 enregistrements il s'arrête de façon visible au lieu de deviner la suite.

**Essai du 11/12/2026 : le modèle UAM tourne sur un Cortex-M33 émulé.** Le QEMU du
SDK PebbleOS a une machine `pebble-emery` (obelix). Un harnais nu `no_std`, hors dépôt, y a
passé les 67 + 8327 vecteurs de vérité : mêmes bits que sur le Mac, en flottants logiciels, avec
le FPU en `softfp` et en `hf`. Le compilateur n'émet aucune opération fusionnée dans le modèle.
Environ 1 à 1,8 Ko de code, 1,1 Ko de poids, 0,5 Ko de pile. Limites : émulation, pas la puce
SiFli ; pas de PebbleOS autour ; routines 64 bits de Rust, pas celles de la libgcc.

**M0, fait le 11/12/2026 : PebbleOS se construit sur le Mac.** `obelix@pvt`, étiquette
`v4.48.2`, sources non modifiées, emplacements 0 et 1 et paquet fusionné, dans
`/Users/mtr/pebbleos-build/out/` (hors dépôt). Jamais démarré, jamais flashé. Mesuré à l'édition
de liens : 1,93 Mo de flash sur 3 Mio (1,16 Mio libre), environ 118 Ko de RAM noyau restante
(calcul, pas mesure sur la montre). Options C : `star-mc1`, `softfp`, `fpv5-sp-d16`, `-Os` ;
cible Rust `thumbv8m.main-none-eabi`. Lu dans les sources : une seule connexion BLE configurée
(`CONFIG_NIMBLE_BLE_MAX_CONNECTIONS=1`), rôle central compilé mais jamais utilisé, politique de
sécurité globale (connexions sécurisées seulement), limite du contrôleur SiFli inconnue ; Rust
documenté comme application à la place de l'application par défaut, pas comme bibliothèque à
côté du firmware. À vérifier avant tout sideload : la place des métadonnées de version dans
l'image, et ce que fait l'application du téléphone devant une version égale.

Invariants de sécurité de la montre (liste minimale, à compléter avec `BASE.md`) :
1. Tout ordre expire seul sur la pompe.
2. Tout doute → pas de nouvel ordre, basal de la pompe.
3. Pas de dose sur une glycémie périmée.
4. Plafonds reçus du téléphone, en lecture seule sur la montre.
5. Un seul écrivain pour la pompe (jeton).
6. Journal écrit avant l'envoi.
7. Bolus incertain = bolus compté, et arrêt jusqu'à relecture de la pompe.
8. Relecture après chaque ordre.
9. Heure fiable ou pas de dose.
10. Réconciliation avec la pompe à chaque démarrage.
11. Alarme locale forte, et alarme vers le parent.
12. Une personne peut toujours arrêter la boucle, sur la montre et sur la pompe.

### 6.1 Recherche M0 (09/12/2026, lecture du dépôt et de la documentation PebbleOS, rien vérifié sur la montre)

La montre est arrivée le 09/12/2026. Faits lus dans `coredevices/PebbleOS` et sa
documentation, qui corrigent ou précisent ce plan :

- **Carte** `obelix` : SiFli SF32LB52J (Armv8-M avec FPU), 512 Kio de RAM, 16 Mio de PSRAM
  d'appoint, 32 Mio de flash externe, pas de flash interne.
- **Cible Rust** : le firmware est compilé en `softfp`, donc `thumbv8m.main-none-eabi` avec
  `-Ctarget-cpu=cortex-m33`. `eabihf` ne convient pas pour du code lié au firmware.
- **L'arbre a changé** : la ligne v4.48 et `main` utilisent CMake, Kconfig, un noyau propre
  et l'outil `pbl` ; plus de FreeRTOS ni de waf. Le Rust officiel (`rust/pebbleos`) vise des
  applications au-dessus du noyau ; le lier dans le firmware de la montre n'est pas
  documenté. Les lignes plus anciennes (v4.30) n'ont pas de Rust. La version installée sur
  la montre décide de l'arbre à recompiler.
- **Flash** : paquet `.pbz` envoyé par l'application du téléphone (options de débogage).
  Pas de signature, une somme de contrôle seulement. Deux emplacements, un paquet par
  emplacement, à flasher dans celui qui ne tourne pas.
- **Règles de retour arrière** : un build qui ne vient pas d'une étiquette de version passe
  devant toute version officielle et peut donner un écran noir sur cette carte ; toujours
  compiler avec `CONFIG_RELEASE=y` depuis une étiquette de version. Entre versions
  officielles la plus haute gagne. Le firmware de secours (Retour + Sélection + Haut, 5 s)
  invalide les deux emplacements ; c'est le seul retour sans ouvrir la montre. Ne jamais
  flasher un firmware de secours ni un chargeur de démarrage.
- **BLE aujourd'hui** : la montre est un périphérique, une connexion, un appairage, une
  seule politique de sécurité pour tous les liens. Hôte NimBLE, contrôleur SiFli fermé,
  nombre maximal de liens non trouvé. Pas d'API BLE pour les applications. Le précédent
  OpenMinimed a deux liens, montre en périphérique, vérifié sur une autre puce. La porte
  GM2 (montre centrale, trois liens) n'a donc aucun appui en amont. Premier essai peu
  coûteux : l'exemple `nimble/central_hr` sur la vraie montre.
- **Veille** : pas de mode « Stand-By » ; états de repos du noyau, niveaux d'exécution
  (dont un niveau basse énergie à 4 % de batterie) à traiter un par un.
- **Heure** : base de temps sur un oscillateur RC recalé par le téléphone, dérive sans
  téléphone non documentée. À mesurer pour l'invariant 9.
- **Stockage** : système de fichiers de 21,56 Mio partagé avec les applications, fichiers
  de taille fixe, 8 fichiers ouverts au plus, remplacement atomique à la fermeture.
- **Émulateur** : QEMU pour cette carte, sans radio.
- **Autonomie** : à mesurer dès M0 (le seul fork mesuré consomme 3,5 à 4 fois plus que le
  firmware d'origine, cause non trouvée).

## 7. Piste D : données et continuité

### D1. Format du journal

L'enregistrement d'un tick sur la montre est **la même structure que la capture de
rejeu** de C1 (schéma de C0.6) : entrées, réglages, état, décision. Trois effets :
- le téléphone peut rejouer chaque tick de la montre et vérifier la décision ;
- le téléphone remplit `aimiMlSamples` par le chemin habituel (`MlCapture`), avec les
  valeurs que la montre a vraiment utilisées ;
- pas de second format à maintenir.

Taille : à mesurer en C0.6. Budget : moins de 1 ko par tick, soit environ 4 Mo pour
14 jours, pour ~20 Mio disponibles.

### D2. Ingestion sur le téléphone

Ordre imposé : glycémies → traitements → lignes d'entraînement.

| Donnée | Chemin | Clé contre les doublons |
|---|---|---|
| Glycémies | `insertCgmSourceData` | horodatage + capteur |
| Bolus, SMB, basaux temporaires | `PumpSync` | pumpId + type + numéro de série |
| Pas, fréquence cardiaque | à créer | clé stable à définir (aujourd'hui : identifiant de ligne seulement) |
| Décisions | à créer | horodatage + identifiant d'appareil |
| Lignes d'entraînement | `MlSampleStore` | (`timestamp`, `provenance`) ; ajouter l'appareil pour éviter une collision à la milliseconde |

Contraintes :
- synchro en moins de 2 jours, sinon la ligne sort du corpus (`MAX_COMPLETION_AGE_MS`) ;
- le téléphone ne recalcule pas les valeurs que la montre a utilisées (TDD par exemple) :
  il les garde, comme pour `deliveredSmbU` ;
- transport : service GATT dédié sur le lien montre ↔ téléphone, à confirmer en M2.

### D3. Passage du jeton

Ce qui passe d'un appareil à l'autre, dans les deux sens : état du moteur, état du
pilote pompe (`MedtrumHandover`), historique d'insuline d'une durée d'action,
paramètres lents avec leur date, instantané des réglages, fichier modèle `.aimi`.
Le capteur n'a pas besoin de passage : la montre a son propre emplacement.

Pendant que la montre tient le jeton, le téléphone ne se connecte pas à la pompe et
devient suiveur. Ce relais n'existe pas aujourd'hui.

## 8. Amendements de spec à écrire

| Sujet | Spec | Amendement |
|---|---|---|
| FLOAT32 sur la montre | SPEC 3 D.3 | autoriser le f32 sur une carte avec FPU |
| Fonctions `libm` | règle du workspace Rust | ajouter `log`, `pow`, `acos` |
| Repli sans TFLite | SPEC 7 §8 question 0 | définir le repli et la base du veto hypo |
| Identité de l'hôte montre | SPEC 6 A2, §5.2 | même hôte quand le cœur est le même binaire logique ; ajouter l'appareil dans la ligne |
| Version de baseline | SPEC 7 | la baseline 3 est la sortie de `modelUAM.tflite` ; à redéfinir quand le modèle `.aimi` la remplace |
| Lignes venant d'un autre appareil | SPEC 1 | chemin d'écriture, ordre, clé |
| Lecture capteur par la montre pour la boucle | — | `OnePlusDisplaySlot.mayFeedLoop` l'interdit aujourd'hui |

## 9. Décisions

Règle donnée par l'auteur le 27/11/2026 : le but est de pouvoir envoyer la boucle sur
la montre. Chaque décision se prend dans ce sens.

### 9.1 Décisions de l'auteur (27/11/2026)

| Sujet | Décision |
|---|---|
| Repli sur TFLite | Pas un sujet sur la montre. TFLite disparaît à terme ; aucun repli TFLite n'est conçu pour la montre. |
| Licence | Hors du périmètre de ce plan. |
| Gel d'AIMI | Pas de gel. Les modifications d'AIMI faites pendant le portage sont notées en section 13 pour être reportées. |

### 9.2 Décisions prises pour aller vers la montre (révisables par l'auteur)

| # | Sujet | Décision |
|---|---|---|
| 1 | Fonctions mathématiques qui divergent | La référence est la crate Rust `libm`, partout. Si une fonction diverge sur la JVM ou sur Kotlin/Native, le chemin de dose Kotlin appelle l'implémentation Rust. |
| 2 | État porté | Il est persisté à chaque tick, dans une structure versionnée. C'est obligatoire pour le passage du jeton. Un âge maximal fait repartir d'un état neutre. |
| 3 | Porte d'une tranche | Zéro divergence sur le jeu de rejeu, puis zéro divergence en ombre pendant 14 jours, sur Android et sur iOS. |
| 4 | Paramètre lent périmé | La fonction concernée devient neutre, c'est visible et noté dans le journal. Si la fonction est une sécurité, maintien sûr. |
| 5 | Précision sur la montre | f32 pour le modèle `.aimi` ; f64 pour le cœur de dose, comme sur le téléphone. |
| 6 | Modèle qui ne peut pas répondre | Pas de SMB sur ce tick, et règle de maintien sûr pour le basal. Aucune valeur TFLite. |
| 7 | Lecture capteur par la montre | Elle alimente la boucle quand la montre tient le jeton. `OnePlusDisplaySlot.mayFeedLoop` sera amendé à l'étape M7. |

### 9.3 Encore ouvert

- `BASE.md` (coque de sécurité montre, jeton d'autorité) : à retrouver avant M5 et D3.
  S'il reste introuvable, ces deux étapes le réécrivent à partir de la section 6.

## 10. Risques

| Risque | Effet | Parade |
|---|---|---|
| Trois liens BLE instables sur la puce | pas de boucle autonome avec téléphone connecté | porte GM2 tôt ; repli : téléphone connecté pour la synchro seulement |
| Égalité au bit près hors d'atteinte sur un paquet | tranche bloquée | référence `libm` par FFI ; sinon décision explicite de l'auteur sur ce paquet |
| AIMI change pendant le portage | double travail, dérive | règle de bascule ; décision 9 |
| Purification plus longue que prévu | retard de tout le reste | G1 donne la liste exacte des lectures cachées avant de commencer |
| Autonomie trop courte | montre inutilisable pour un enfant | mesure dès M2 ; intervalles BLE relâchés |
| Amont PebbleOS très actif | coût de rebase | fork mince : un service, peu de changements dans le code existant |
| RAM du cœur complet sur la montre | T6 ne tient pas | mesure à chaque tranche en M1 |

## 11. Ordre de grandeur

Ce ne sont pas des engagements. Les périodes d'ombre fixent le calendrier plus que
l'écriture du code.

| Bloc | Ordre de grandeur |
|---|---|
| C0 | quelques jours |
| C1 | une à deux semaines |
| C2 | plusieurs semaines : c'est le plus gros bloc |
| T1 à T4 | une à deux semaines d'écriture chacune, plus l'ombre |
| T5 à T7 | plusieurs mois au total |
| M0 à M2 | deux à trois semaines après réception de la montre |
| M3, M4 | plusieurs semaines chacun |

## 12. Première étape proposée

C0.1 à C0.3 (squelette des crates, cibles embarquées, CI), puis C0.4 et C0.5 (charte
numérique et test croisé des primitives). Aucune de ces étapes ne touche au chemin de
dose. En parallèle, préparation de M0 : clone et build de PebbleOS sur le Mac.

## 12 bis. Conception de C1 (27/11/2026)

Constats sur l'existant :
- le moteur complet n'est construit que dans `androidHostTest` (`ShellDecisionTraceTest`
  et trois autres), avec Mockito et de la réflexion JVM. Le premier rejoueur vit donc là ;
  un rejoueur en code commun n'est pas possible avant C2 ;
- aucun test ne fait tourner le vrai tick de bout en bout : les 9 scénarios de
  `ParityAndroidFixture` sont des traces d'étages ;
- les caches (`AimiSingleFlightCache`) ne bloquent jamais : ils rendent la valeur d'un
  rafraîchissement antérieur. Il faut donc enregistrer la valeur rendue au tick, pas
  l'appel à la base.

Choix :

| Lecture cachée | Enregistrement | Rejeu |
|---|---|---|
| Réglages | copie de toutes les clés listables au début et à la fin du tick ; chaînes sur liste blanche seulement (les autres peuvent contenir des secrets) | `ReplayPreferences` : répond depuis la copie, note chaque lecture, lève une erreur sur une clé absente |
| Horloge | une source d'horloge unique derrière `aimiWallClockMs()` ; liste ordonnée des valeurs rendues au fil du tick | la liste est rendue dans le même ordre ; un nombre de lectures différent est un constat |
| Fuseau | identifiant noté une fois par tick | fuseau du processus de test |
| Caches et calculateurs | observateur sur `get()` ; décorateurs pour les appels directs (`persistenceLayer`, TDD, TIR) | cache figé, jamais de rafraîchissement |
| État porté | pas de photo des 420 variables : une session commence au premier tick après le démarrage | instance neuve, tous les ticks rejoués dans l'ordre |
| Fichiers | copie des fichiers d'apprentissage au début de la session | stockage en mémoire préchargé |
| Effets (notifications, bus, interface) | bouchons qui notent les appels | liste d'effets comparée |

Périmètre du rejeu : `determine_basal` seulement, pas `OpenAPSAIMIPlugin.invoke`. C'est
la frontière du futur cœur Rust : la coque prépare les entrées, le cœur décide.

Tous les types de C1 vivent dans `openAPSAIMI/parity` (module `:plugins:aps`). Les
modules `aimi-contracts` et `aimi-testkit` ne sont pas touchés pour l'instant.

Étapes :

| # | Étape | État |
|---|---|---|
| C1.a | Enveloppe de capture, objets de transfert pour les types de la base, décorateurs d'enregistrement | fait (27/11), tests verts sur JVM, Android hôte et simulateur iOS |
| C1.b | Copie des réglages et `ReplayPreferences` | fait (27/11), idem |
| C1.c | Source d'horloge, observateur et mode figé des caches, photo de diagnostic de `AimiCausalState` | fait (27/11), idem |
| C1.d | Enregistreur de session branché autour de `determine_basal` | fait (27/11), tests verts sur JVM, Android hôte et simulateur iOS |
| C1.e | Banc de rejeu dans `androidHostTest` et comparateur | fait (28/11) : voir 12 ter |
| C1.f | Jeux de ticks : scénarios synthétiques dans le dépôt, sessions réelles hors dépôt | après e |

Les captures contiennent des données de santé. Elles restent dans le stockage de l'app
et hors du dépôt ; le dépôt ne reçoit que des scénarios synthétiques.

Rien de C1.a, b, c n'est encore appelé par le chemin de dose. Les seuls fichiers du
chemin de dose modifiés sont `AimiWallClock.kt`, `AimiSingleFlightCache.kt` et
`DetermineBasalInvocationCaches.kt` : sans enregistreur ni rejeu, une lecture volatile
ou un test de nullité en plus, et les mêmes valeurs.

À régler en C1.d :
- donner un nom aux 13 caches de `DetermineBasalAIMI2.kt` et laisser l'enregistreur les
  atteindre ;
- dès que l'horloge est enregistrée, poser aussi un observateur sur
  `DetermineBasalInvocationCaches`, sinon le nombre de lectures diffère au rejeu ;
- enregistrer les écritures en base du tick comme effets ;
- décider du sort d'une lecture de cache qui revient après la fin du tick ;
- `OApsAIMIContextStorage` : capture structurée sans le texte libre ;
- `PregnancyDueDateString` : enregistrer le nombre de jours, pas la date ;
- les notes (bolus, glucides, événements) sont gardées, car le chemin de dose y cherche
  des mots-clés : une capture contient du texte libre.

Constats de C1.d, à traiter en C1.e ou en C2 :
- les arguments sont enregistrés après le tick, alors que `applyGestationalAutopilot`
  modifie le profil en place (basal, sensibilité, ratio glucides) ; la capture version 1
  a le même défaut. Il faut une copie avant le tick ;
- les chargeurs de cache passent par les mêmes décorateurs sur d'autres fils : leurs
  lectures se mêlent à celles du tick, dans un ordre qui varie ;
- quatre valeurs de cache n'ont pas d'objet de transfert et sont écrites comme du texte :
  instantané TIR, contexte glucides, profil effectif, historique de trajectoire ;
- une vingtaine de classes gardent leur propre accès à la base (`ContextManager`,
  `HealthContextRepository`, `UnifiedReactivityLearner`, fournisseurs de pas,
  `TrajectoryHistoryProvider`...) et ne sont pas enregistrées ;
- une vingtaine de fichiers lisent l'horloge sans passer par `aimiWallClockMs()`, dont
  `GestationalAutopilot` qui lit la date du jour ;
- les clés composées et l'argument `mlTick` ne sont pas capturés.

Test instable vu le 27/11 sur le simulateur iOS, sans lien avec C1 :
`AimiHormonitorStudyExporterTest.anEventIsWrittenAsOneJsonLineWithTheHashedDatasetId`
(une exception de pointeur nul dans l'attente du fichier ; passe quand on relance).

Autre test instable, vu le 28/11 dans la suite CI complète, sans lien avec ce chantier
(module `:plugins:source`, non touché) :
`DexcomOnePlusPluginLifetimeTest.onStop does not build a driver only to shut it down`
(attendu 3, obtenu 5 ; passe seul).

Vu au passage, non modifié : `AimiSingleFlightCache.refresh` protège contre un double
chargement par un test suivi d'une écriture, pas par une opération atomique. À mesurer
et traiter à part.

## 12 ter. Premier résultat de l'oracle (28/11/2026)

Banc : `androidHostTest/.../openAPSAIMI/parity/` (`AimiReplayRig`, `AimiReplayDiff`,
`AimiReplayScenarios`, `AimiG1ReplayTest`). Trois scénarios synthétiques, 20 ticks :
stable à la cible, montée de 120 à 220 mg/dL, descente de 130 à 70 mg/dL.

**L'enregistreur ne change pas la dose.** Capture éteinte, allumée, puis éteinte : les
20 ticks donnent le même `RT` au bit près, textes compris. Ce test doit rester vert.

**Porte G1 : 0 tick sur 20.** Tous s'arrêtent au même premier écart : le tick ne se sert
pas seulement de son argument `glucose_status`. Il appelle
`glucoseStatusCalculatorAimi.compute(true)`, qui lit la table de glycémies du calculateur
d'IOB, et rien n'enregistre cette lecture. Le tick rejoué sort en « no GS ».

**Derrière ce premier écart** (la table de glycémies est portée à côté des captures ;
ce n'est pas G1) : tous les champs numériques du résultat sont identiques au bit près
sur les 20 ticks. Seuls des textes diffèrent. Les écritures de réglages, les écritures
en base et les effets sont égaux, et aucune clé de réglage ne manque.

Écarts, par ordre de poids. C'est la liste de travail de C2 :

| # | Écart | Étape |
|---|---|---|
| 1 | Table de glycémies lue par le tick, non enregistrée | C1.g, puis C2.4 |
| 2 | `Therapy.refreshBlocking` : le tick attend une lecture faite sur un autre fil, qui lit l'horloge hors enregistrement | C2.1, C2.4 |
| 3 | `UnifiedReactivityLearner` a son propre accès à la base ; son facteur agit sur la dose | C2.9 |
| 4 | `dateUtil.now()` lu 42 à 57 fois par tick, jamais enregistré | C2.1 |
| 5 | La partie version 1 de la capture perd des champs : état glycémique (dont le capteur), durée du basal temporaire, autosens, glucides | C1.g |
| 6 | `apsUseSmb` reste faux dans toutes les captures | C1.g |
| 7 | État global hors du moteur : une dizaine de singletons de plus que la liste de remise à zéro des tests, et l'initialisation de `PhysioContextMTR` qui lit l'horloge une fois par processus | C2.5 |
| 8 | Non exercé par le banc : `kinetics_view`, `mlTick`, profil effectif, fichiers d'apprentissage | C1.g, C2 |

Angles morts du banc : 21 collaborateurs sont des bouchons à réponse fixe (liste tenue
dans un test, qui ne doit que raccourcir). Le reste est réel : apprentissages, Autodrive,
moteur de basal, contexte, trajectoire, calculateur de glycémie.

Étape ajoutée, **C1.g** : fermer les écarts 1, 5 et 6 dans l'enregistreur, puis
remesurer G1.

### 12 ter.1 Deuxième mesure, après C1.g (28/11/2026)

Fermés : la glycémie (écart 1), `dateUtil.now()` du moteur (écart 4), les arguments
complets (écart 5), `apsUseSmb` (écart 6).

Rejeu strict, à partir des captures seules, sans table portée à côté :

| | Stable | Montée | Descente |
|---|---|---|---|
| Champs numériques qui diffèrent | 0 sur les 6 ticks | 0 sur les 8 | 0 sur les 6 |
| Écritures de réglages, écritures en base, effets qui diffèrent | aucun | aucun | aucun |
| Clés de réglage non enregistrées | aucune | aucune | aucune |
| Champs de texte qui diffèrent, par tick | 0 puis 28 | 0 puis 29 à 30 | 0 puis 27 |
| Ticks « exacts » au sens de G1 | 0 / 6 | 0 / 8 | 0 / 6 |

Tous les nombres du résultat et toutes les écritures se rejouent donc au bit près. Aucun
tick n'est encore « exact », parce qu'il reste des lectures non enregistrées et des
textes différents. Trois causes, toutes du ressort de C2 :

1. `Therapy.refreshBlocking` lit les événements sur un fil d'entrée-sortie pendant que
   le tick attend ; la lecture n'est pas dans la capture.
2. `UnifiedReactivityLearner` a son propre accès à la base et sa propre horloge. Son
   bloc `REACTIVITY_LEARNER` manque dans le journal rejoué : c'est l'origine de presque
   tous les écarts de texte, et de l'écart d'une lecture d'horloge.
3. `DateUtil.now()` lu par un collaborateur avec sa propre référence (2 à 3 lectures par
   tick sur le banc, depuis `UnifiedReactivityLearner` et `ContextManager`).

Choix faits en C1.g :
- la glycémie est enregistrée au niveau du **résultat du calculateur**, pas de la table.
  `GlucoseStatusCalculatorAimi` garde un état caché (le filtre global `accelFiltered`,
  un cache de 30 s) : la table seule ne redonnerait pas le même résultat sur un
  téléphone. En rejeu, le calculateur est donc un bouchon ;
- les lectures de glycémie identiques dans un même tick ne sont écrites qu'une fois ;
- sept sites d'appel de `DetermineBasalAIMI2.kt` passent par quatre petites fonctions
  d'accès. Tant que la capture n'a jamais été allumée, cela coûte un test de nullité ;
- la version du schéma reste 2 ; les nouveaux champs ont des valeurs par défaut.

Taille d'une capture : environ 150 ko de JSON par tick sur les scénarios synthétiques
(3 h d'historique de glycémie), soit environ 15 Mo pour une session de 100 ticks.

## 12 quater. C2.0 : le verrou de comportement (28/11/2026)

C2 déplace du code dans le chemin de dose. Chaque déplacement doit laisser la dose
identique. Le verrou le prouve.

- 19 scénarios synthétiques, 158 ticks, dans `AimiReplayScenarios` : stable, montée,
  descente, repas déclaré, montée rapide non déclarée (Autodrive V3), plateau haut,
  chute rapide (arrêt sur seuil bas), hypo puis rebond, nuit, cible temporaire haute et
  basse, SMB coupé par réglage, SMB refusé par l'argument, mode repas par note, mode
  sport par note, note d'arrêt, marche avec fréquence cardiaque élevée, profil de petit
  enfant, profil d'adulte à forte TDD.
- `AimiScenarioCoverageTest` vérifie que chaque scénario fait ce que son nom annonce.
- `AimiDoseLockTest` compare chaque tick à deux fichiers de référence
  (`androidHostTest/resources/aimi-dose-lock/`) : `numbers.txt` (tous les champs non
  textuels de `RT` en bits bruts, écritures de réglages, écritures en base, effets) et
  `texts.txt` (`reason`, journaux).
- Règle : une étape de C2 ne change pas `numbers.txt`. Un vrai changement de
  l'algorithme le réécrit dans le même commit (`AIMI_DOSE_LOCK_WRITE=1`, l'exécution
  échoue toujours) et se note en section 13.

Limites du verrou : 21 collaborateurs restent des bouchons ; pas de notes d'entrée
utilisateur ni de glucides en base ; `kinetics_view`, `mlTick`, le profil effectif, TPO,
l'auditeur, le cycle et la grossesse ne sont pas exercés ; les textes traduits sont tous
remplacés par un mot fixe.

Le `ProfileFunction` du banc répond `null` à toute lecture de profil : rien ne bouchonne
`getProfile` et `rigDefault` rend `null` pour un type qui l'accepte. C'est volontaire, et le
moteur et le coordinateur d'entraînement basal partagent la même instance pour voir le même
`null`. Conséquence : la branche « outcome » de `BasalMlTrainingCoordinator` n'est jamais
exercée ici ; elle l'est par
`BasalMlTrainingCoordinatorTest.smbInEveryWindowStillReachesTraining`. Ne pas acheter cette
couverture en donnant un profil au banc : son `BasalNeuralLearner` est le vrai et
`BooleanKey.OApsAIMIT3cAdaptiveBasalEnabled` est actif par défaut, donc un modèle publié
pendant un rejeu doserait le tick suivant du même scénario.

Nouveaux écarts de rejeu révélés par ces scénarios (liste de travail de C2) :

| Scénario | Écart | Cause |
|---|---|---|
| Modes par note (repas, sport, arrêt) | 8 à 12 champs numériques par tick, maintien sûr au rejeu | les notes lues par `Therapy` ne sont pas dans la capture ; quatre clés de prébolus diffèrent |
| Marche avec fréquence cardiaque | `rate` : 0,0 enregistré, 0,28 à 0,48 rejoué | les réponses de l'adaptateur physio ne sont pas dans la capture |
| Plateau haut, hypo puis rebond | `learnersInfo` seulement | facteur de `UnifiedReactivityLearner` absent au rejeu |
| Les 13 autres | aucun champ numérique | — |

État global trouvé : `Therapy` garde sa dernière photo des notes dans un champ statique,
partagé par tous les moteurs du processus et jamais vidé.

Limite du banc à connaître : il n'écrit jamais de bolus délivré en base. Un prébolus
demandé y reste donc « non confirmé » et est proposé à nouveau aux ticks suivants. Sur
un téléphone, la confirmation en base l'arrête.

Ordre de C2 qui en découle :

| # | Étape | État |
|---|---|---|
| C2.a | Les notes et événements de `Therapy` deviennent une entrée préparée avant le tick ; plus de champ statique | écrit (28/11), voir 12 quinquies |
| C2.b | Le facteur de `UnifiedReactivityLearner` devient une entrée | écrit (28/11), voir 12 sexies |
| C2.b2 | L'adaptateur physio devient une entrée (4 sous-étapes) | écrit (29/11), voir 12 septies |
| C2.c | Une seule heure par tick | fait (30/11) : plus aucune lecture d'horloge dans le tick hors des 11 gardées exprès ; voir 12 octies et 12 nonies |
| C2.d | Le calculateur de glycémie perd son état caché | étapes 1 à 3 écrites (29/11) : 22 tests de caractérisation, 8 scénarios dont le statut vient de la table (verrou : 36 scénarios, 316 ticks, rejeu exact), fonction pure `AimiGlucoseFeatureRules` ; étapes 4 à 7 écrites (30/11) : filtre sans état, la table de glycémie est une entrée du tick, plus de cache ; voir 12 nonies |

## 12 quinquies. C2.a : les notes deviennent une entrée (28/11/2026)

Avant : `Therapy(persistenceLayer)` était construit à 7 endroits. Une seule lecture était
forcée (au début du tick, avec un fil bloqué sans délai maximal) ; les autres prenaient
la dernière photo dans un champ statique. Les modes étaient calculés avec une horloge
lue sur un autre fil, les durées avec une nouvelle lecture d'horloge à chaque appel.
Les suppressions après une note d'arrêt se faisaient à l'intérieur de la lecture, y
compris depuis des rafraîchissements de fond.

Après :
- `AimiTherapyNotes` : valeur immuable (événements, heure de lecture, lecture échouée) ;
- `AimiTherapyNotesReader` : la lecture, faite par la coque avant le tick, avec la même
  requête, la même fenêtre de 24 h et le même filtre ;
- `Therapy(notes, nowMs)` : calcul pur. Plus de base, d'horloge, de champ statique ni
  de fil bloqué ;
- `determine_basal` reçoit les notes par un paramètre **obligatoire**, sans valeur par
  défaut : une valeur par défaut voudrait dire « aucune note » et couperait en silence
  les modes repas, sport et arrêt ;
- les notes sont dans la capture (`fullArguments.therapyNotes`).

Verrou : `numbers.txt` inchangé sur les 158 ticks. `texts.txt` réécrit : valeurs en
millisecondes dans deux lignes de journal (le tick lit l'horloge 8 à 9 fois de moins),
et nom de la tranche horaire (voir ci-dessous).

Rejeu : les trois scénarios par note ne tombent plus en maintien sûr et n'ont plus aucun
écart numérique. Plus aucune lecture non enregistrée sur le fil du tick, dans les 19
scénarios.

Différences de comportement sur un téléphone, à valider par l'auteur :
1. tous les temps de `Therapy` sont l'heure du tick. Avant, les drapeaux de mode étaient
   calculés un peu plus tard (le temps que `invoke` prépare le tick) ; une note qui se
   termine dans cet intervalle peut tomber de l'autre côté ;
2. un `setTempBasal` appelé avant l'étape des notes voit les notes de ce tick, plus
   celles du tick précédent ;
3. après une lecture échouée, les drapeaux sont recalculés à l'heure du tick à partir
   des dernières notes connues ; avant ils restaient figés ;
4. les suppressions après une note d'arrêt ne se font plus que dans le tick, plus depuis
   les rafraîchissements de fond ni au démarrage, et pas quand la lecture a échoué ;
5. `basalLimitModeNow` calcule les drapeaux au moment de l'appel.

Fuite trouvée et fermée : `UnifiedReactivityLearner.currentHourOfDay()` lisait
`Clock.System` directement. Elle ne servait qu'à une ligne de journal et à l'état
publié ; la dose passait déjà par `getCombinedFactor(work.hourOfDay)`, donc par l'heure
du tick. Le fichier des textes n'était juste qu'entre 11 h et 16 h. La tranche horaire
vient maintenant de l'horloge AIMI.

Bord sensible à la milliseconde, à traiter en C2.c : `BasalNeuralLearner` date chaque
échantillon du gouverneur de basal avec `aimiWallClockMs()` et ne lui donne son résultat
que si son âge est entre 20 et 45 minutes. Avec des ticks espacés de 5 minutes pile, un
échantillon tombe exactement sur le bord des 20 minutes, et quelques lectures d'horloge
de plus ou de moins dans le tick décident s'il compte à ce tick ou au suivant. Sur le
banc, cela a déplacé `n` et `mae` du gouverneur sur trois ticks du scénario de nuit,
sans effet sur la dose (le gouverneur était en phase d'échauffement). Hors échauffement,
le gouverneur pose des planchers : ce bord pourrait alors atteindre des nombres. Il faut
dater l'échantillon avec l'heure du tick.

Restent dans le tick, pour une étape suivante : les suppressions après une note d'arrêt
(`deleteModeNotesOnStop`, à transformer en effet) et la lecture bloquante des bolus de
`AimiLegacyPrebolusDelivered`.

## 12 sexies. C2.b : le facteur de réactivité devient une entrée (28/11/2026)

Avant : l'analyse de `UnifiedReactivityLearner` était déclenchée deux fois par tour de
boucle, dans `invoke` avant le tick puis dans le tick lui-même, tard, après les sites de
dose. Le tick lisait l'état de l'apprentissage à six endroits : avant ce second
déclenchement pour la dose, après pour les textes.

Après :
- `AimiReactivityInput` : photo immuable (facteur global, facteur court terme, facteurs
  par tranche horaire, alerte de fréquence cardiaque nocturne, état publié) ;
- `combinedFactor(heure)` est un calcul pur, partagé avec l'apprentissage ;
- `determine_basal` reçoit la photo par un paramètre obligatoire ;
- le second déclenchement de l'analyse sort du tick et tourne **après** lui
  (`learnReactivityAfterTick`). C'est l'ordre qui garde le même facteur pour le même
  tick : les sites de dose lisaient déjà l'état d'avant ce déclenchement ;
- la photo est dans la capture.

Verrou : `numbers.txt` inchangé sur les 158 ticks. `texts.txt` réécrit : le bloc
`REACTIVITY_LEARNER` et les mentions `React×` montrent maintenant le facteur avec lequel
le tick a dosé, plus celui appris ensuite dans le même tick ; quinze lignes du
gouverneur de basal bougent encore à cause du bord des 20 minutes (trois scénarios).

**Rejeu : 150 ticks sur 150 sont exacts dans 18 scénarios sur 19**, textes compris, sans
aucune lecture non enregistrée ni écart d'horloge. Seul le scénario de marche garde un
écart (`rate`), dû à l'adaptateur physio.

Différences de comportement sur un téléphone, à valider par l'auteur :
1. les textes de l'apprentissage et `RT.aimiAdaptationStatus` montrent l'état avec lequel
   le tick a dosé. Ils peuvent avoir un tick de retard en mode T3C fragile, après une
   analyse sans assez de données, ou quand la limite de 10 ou 30 minutes tombe entre les
   deux appels ;
2. la seconde analyse tourne après la construction du résultat ; ses lectures en base et
   ses écritures de fichiers se font un instant plus tard ;
3. une exception dans cette analyse faisait tomber le tick en maintien sûr ; elle est
   maintenant notée au journal et le résultat du tick reste ;
4. si le tick est annulé, l'analyse d'après tick ne tourne pas ;
5. l'alerte de fréquence cardiaque nocturne utilisée pour la dose est inchangée ; sa
   seconde lecture se fait après le tick ;
6. `DualEngineSimulator` et l'adaptateur iOS gardent l'ancienne séquence.

Dans `ShellDecisionTraceTest`, une trace attendait un facteur de 0,000 : c'était la
réponse d'un bouchon Mockito non configuré, valeur que le vrai apprentissage ne peut pas
donner (bornes 0,5 à 1,5). Le tick n'interroge plus le bouchon ; les deux lignes
attendues valent maintenant 1,000.

### Adaptateur physio : carte et découpe (C2.b2)

30 sites d'appel dans le chemin du tick. Ce ne sont pas des lectures simples :
- `getMultipliers` rafraîchit la photo santé (lectures bloquantes en base, nouvelle
  horloge, lancement de lectures de la plateforme santé), réécrit la photo du dépôt et
  remplace la trace de décision ;
- la photo peut être réécrite jusqu'à trois fois dans un même tick ;
- trois fonctions du tick **écrivent** dans la trace de l'adaptateur ;
- `invoke` appelle déjà `getMultipliers` avant le tick et applique les facteurs au
  profil ; le tick applique ensuite ses propres multiplicateurs quand l'assistant physio
  est activé. À vérifier avec l'auteur : cette double application est-elle voulue ?

Découpe proposée, un commit par sous-étape, sous le verrou :
1. `AimiPhysioInput` : photo santé après **un seul** rafraîchissement par la coque,
   contexte effectif, activité, alerte nocturne, fréquence de repos, drapeau de note
   d'hypo récente ;
2. les quelque 14 lectures de la photo, le contexte, le garde d'Autodrive et l'auditeur
   lisent cette entrée ;
3. `getMultipliers` est coupé en deux : le rafraîchissement reste dans la coque, le
   calcul devient une fonction pure ;
4. la trace de décision devient un état local au tick, rendu à la coque à la fin.

La sous-étape 3 change un comportement réel : une photo santé par tick au lieu de
jusqu'à trois rafraîchissements. Décision de l'auteur.

## 12 septies. C2.b2 : l'adaptateur physio devient une entrée (29/11/2026)

Les quatre sous-étapes sont faites :
1. `AimiPhysioInput` : photo santé après un seul rafraîchissement par la coque, contexte
   effectif, activité, fréquence cardiaque de repos, drapeau de note d'hypo récente,
   texte de détail, trace de décision d'avant le tick. Paramètre obligatoire de
   `determine_basal`, présent dans la capture ;
2. toutes les lectures du tick passent par cette entrée, y compris le garde d'Autodrive
   (`AutoDriveGater.shouldEngageV3` reçoit la photo) et l'auditeur. Le tick ne rafraîchit
   plus rien ;
3. le calcul des multiplicateurs est la fonction pure `PhysioMultiplierRules.decide`,
   comparée bit à bit à une copie figée de l'ancien calcul sur 20 400 entrées. Même
   arithmétique, même nombre d'applications ;
4. la trace de décision est un état local au tick, rendu à la coque à la fin. Le moteur
   ne tient plus l'adaptateur.

Écarts avec la carte de 12 sexies : 40 sites d'appel et non 30 ; `getDetailedLogString()`
rafraîchissait aussi la photo, à chaque tick, que l'assistant physio soit activé ou non ;
la coque applique ses trois facteurs à chaque tick ; le tick applique ses multiplicateurs
à deux endroits (T9 et après l'étape endo/activité).

Verrou : `numbers.txt` et `texts.txt` inchangés.

**Porte G1 atteinte sur le banc : les 158 ticks des 19 scénarios se rejouent à
l'identique**, nombres et textes, sans lecture non enregistrée ni écart d'horloge. Les
bouchons du banc passent de 21 à 19.

Différences de comportement qui peuvent toucher une dose, à valider par l'auteur :
1. une photo santé par tick (approuvé le 28/11) : les étages d'avant T9 voient une photo
   un peu plus fraîche, ceux d'après une photo un peu plus ancienne ;
2. le garde d'Autodrive ne rafraîchit plus la photo quand elle a plus de 90 secondes : il
   prend celle du tick ;
3. l'effet de bord d'un rafraîchissement (mise à jour de `PatientStateRuntimeRepository`)
   se produit avant le tick et plus au milieu ; non mesuré ;
4. le contexte effectif est lu une fois, plus à chacun des cinq points d'accès ;
5. la lecture de fond des notes d'hypo démarre à chaque tick (avant : seulement avec
   l'assistant activé et une glycémie d'au moins 80). Le drapeau vient toujours de la
   lecture précédente ;
6. un calcul d'ISF en arrière-plan ne peut plus remplacer la trace au milieu d'un tick.

Sans effet sur la dose : horodatage de la trace, texte d'état, replis de lecture
supprimés, lecture groupée des six réglages de la porte cosinus, simulateur, nombre de
rafraîchissements par tour (1 au lieu de 1 à 3), photo passée à l'auditeur.

Décisions prises par l'agent, à confirmer par l'auteur :
- A. `ParityAndroidFixture`, scénario `healthkit-absent` : `eventual` passe de 145 à 148.
  L'ancien scénario faisait échouer la lecture de la photo dans un seul étage, ce qu'une
  photo unique ne peut plus exprimer ; « absent » est maintenant une photo vide pour tout
  le tick ;
- B. le rafraîchissement unique est fait juste avant le tick, à la place de celui de T9 ;
- C. le simulateur n'écrit plus ses décisions dans la trace réelle.

Règle ajoutée pour toute entrée préparée par la coque : **une préparation qui échoue
doit finir en maintien sûr**, comme quand la lecture était dans le tick. La coque ne
laisse pas sortir l'erreur ; elle passe une entrée marquée « échec »
(`AimiPhysioInput.failed`, `AimiReactivityInput.failed`), et le tick lève
`AimiTickInputFailedException` à son début, dans son chemin d'erreur existant. Une
valeur neutre « pas de données » est interdite pour cela : le tick doserait comme si
l'entrée était simplement absente. Les notes avaient déjà leur propre valeur d'échec.
Un tick enregistré en échec se rejoue en échec.

Multiplicateurs physio, constat de lecture (comportement voulu par l'auteur, non
modifié) : la coque les applique une fois au profil à chaque tick ; avec l'assistant
physio activé, le tick les applique encore à deux endroits.

## 12 octies. C2.c : une seule heure par tick (29/11/2026)

### Inventaire mesuré sur le banc

138 chemins d'appel lisent une horloge sur le fil du tick, soit 105 à 138 lectures par
tick : 70 par `aimiWallClockMs()`, 65 par `dateUtil.now()` du moteur, 3 par des
collaborateurs.

| Usage de la valeur lue | Environ |
|---|---|
| Âge ou durée comparé à un seuil | 82 |
| Horodatage dans un journal ou un enregistrement | 30 |
| Heure du jour, jour de la semaine | 10 |
| Mesure de durée d'un étage | 8 |
| Fraîcheur d'un cache | 7 |
| Autre | 1 |

| Classement | Chemins |
|---|---|
| Sûr, converti dans ce passage | 27 |
| À garder (mesure de durée du tick, fraîcheur de trois caches jusqu'à C2.4) | 11 |
| Reste à convertir, un par un | 100, soit 67 endroits |

### Fait

- (i) `AimiTickTime` : heure du tick, fuseau, et heure locale, jour de la semaine et
  week-end calculés une fois. `determine_basal` le reçoit à la place de `currentTime`.
  Le fuseau du tick est dans la capture ;
- (ii) les lectures sûres l'utilisent : heure locale du moteur, horodatages de journaux,
  de CSV et de noms de fichiers ;
- (iii) `BasalNeuralLearner` date l'échantillon du gouverneur et teste son âge avec
  l'heure du tick. Un âge d'exactement 20 minutes compte. Un échantillon mûrit maintenant
  toujours au quatrième tick après le sien ;
- `AimiTickTimeReadsTest` tient la liste exacte des endroits qui lisent encore une
  horloge dans le tick. Elle ne doit que raccourcir.

Le but « aucune lecture d'horloge dans le tick hors liste à garder » n'est pas atteint :
il reste 14 à 58 lectures par `aimiWallClockMs()` et 7 à 50 par `dateUtil.now()` par
tick.

### Verrou des groupes (i) à (iii), réécrit avec l'accord de l'auteur (29/11)

- `numbers.txt` : 7 lignes sur 8146, aucune dans le résultat du tick. Ce sont des
  écritures de réglages du prébolus : un horodatage qui change de 2 à 3 ms, et dans le
  scénario du mode déjeuner l'effacement du prébolus en attente qui passe du tick 7 au
  tick 8 ;
- `texts.txt` : 576 lignes (horodatage du tick, âge des caches, lignes du gouverneur de
  basal).

### Décisions de l'auteur (29/11)

- le champ `now` du moteur est fixé au début du tick ;
- l'intervalle entre deux ticks est exactement la différence des heures de tick ;
- sur un téléphone, les lectures converties utilisent l'heure du début du tour de boucle,
  avec un seul fuseau par tick ;
- condition : aucune dégradation de la gestion de l'hyper ni de l'hypo.

### Groupe (iv), éléments 1 à 3 (29/11)

Rejeu exact sur 158 ticks après chaque élément. Il reste 58 endroits à convertir, 11 à
garder.

| Élément | Ce qui change dans le code | `numbers.txt` | Résultat du tick |
|---|---|---|---|
| 1. champ `now` | `now` vient de l'heure du tick ; `setNow` et sa lecture d'horloge sont supprimés | 4 lignes | aucun champ ; l'effacement du prébolus en attente revient au tick 7 |
| 2. prébolus | `applyLegacyMealModes` reçoit l'heure du tick et ne lit plus d'horloge (11 lectures) | 75 lignes | une décision change, voir ci-dessous ; le reste est de l'horodatage à 1 à 12 ms près |
| 3. intervalle exact | `ContinuousStateEstimator`, `AutodriveEngine.tick`, `proposeBasalOnlyTbr` n'ont plus d'horloge par défaut ; lecture d'initialisation de `ThyroidPreferences` | 1 ligne | « petit enfant », tick 1 : `result.units` change de 2,4e-7 en relatif |

**Les bords exactement sur la grille de 5 minutes.** Dans le banc, les ticks sont séparés
d'exactement 5 minutes. Un événement placé à un multiple exact de 5 minutes tombe donc
pile sur un seuil, et avant la conversion c'était le nombre de lectures d'horloge qui
tranchait, à la milliseconde. Deux cas :

- *mode déjeuner, tick 6* : le prébolus demandé au tick 0 expire exactement à l'heure du
  tick 6. Le test est `maintenant < expiration`, donc le report s'arrête au tick 6 au lieu
  du tick 7. Conversion gardée : le résultat suit maintenant le code, plus le compte de
  lectures ;
- *plateau haut, tick 6* : un bolus se trouve exactement 60 minutes avant le tick. La
  lecture qui fixe la fenêtre « bolus de la dernière heure » a été laissée sur l'horloge,
  car la convertir change une décision de basal dans ce scénario. À reprendre à l'élément 7
  en deux temps : d'abord sortir ce bolus de la grille dans le scénario (verrou réécrit,
  code inchangé), puis convertir la lecture (aucun nombre ne doit bouger).

Règle pour tout nouveau scénario : placer chaque horodatage 2 à 3 minutes hors de la
grille. Une conversion correcte ne bouge alors aucun nombre.

### Scénarios à écrire avant de convertir le reste (étude du 29/11)

Ordre retenu, du moins cher au plus cher. Tous les scénarios sont synthétiques.

1. conseiller de repas : fenêtre automatique, déclenchement explicite puis période
   réfractaire, estimation périmée ;
2. contexte : fin d'une activité, repas lent qui passe son délai d'absorption ;
3. T3C, ancien chemin : montée jusqu'au plancher d'hyper, Autodrive en ombre ;
4. endométriose (fin d'une poussée) et heure du dernier bolus dans l'IOB ;
5. cycle et grossesse sans date ; puis la date du tick devient une entrée de
   `WCycleEstimator` et de `GestationalAutopilot` (ils lisent aujourd'hui la date du
   système, que `AimiTickTimeReadsTest` ne voit pas) ; puis les scénarios de minuit ;
6. auditeur : actif et silencieux, puis expiration d'un facteur ISF ;
7. T3C natif ;
8. le vrai `TpoOrchestrator` dans le banc (le double actuel ne fait rien, alors que TPO est
   actif par défaut), puis fin d'un Boost manuel et début d'une session après hypo ;
9. le vrai `AuditorOrchestrator` dans le banc, avec un service d'IA qui échoue s'il est
   appelé.

Un nouveau scénario fait apparaître de nouveaux endroits dans `AimiTickTimeReadsTest`.
Ordre de travail : le scénario et son verrou d'abord, l'endroit étant ajouté à la liste
pour un temps ; la conversion ensuite, avec un verrou qui ne doit pas bouger.

### Ordre proposé pour le groupe (iv), un passage de verrou par élément

1. le champ `now` du moteur ;
2. le groupe du prébolus (horodatages et âges vont ensemble) ;
3. `ContinuousStateEstimator`, `AutodriveEngine.tick` et la lecture d'initialisation de
   `ThyroidPreferences` : l'intervalle entre deux ticks devient exactement 5,0 minutes,
   donc `result.units` bougera dans ses derniers bits dans les scénarios Autodrive ;
4. hystérésis d'hypo et post-hypo ;
5. temps passé au-dessus du seuil haut ;
6. mémoire des repas et RBT ;
7. fenêtres d'activité, historique de basal, recherches de bolus ;
8. PK/PD ;
9. apprentissages et le reste ;
10. `GlucoseStatusCalculatorAimi`, avec C2.d.

Les chemins que le verrou n'exerce pas (T3C, conseiller de repas, contexte, TPO,
auditeur, cycle, grossesse) demandent des scénarios avant qu'on y change une lecture.

### État au soir du 29/11

Neuf scénarios ajoutés (conseiller de repas ×3, contexte ×2, T3C ancien chemin ×2,
endométriose, heure du dernier bolus) : le verrou couvre 28 scénarios et 238 ticks, le
rejeu est exact sur les 238. Les éléments 4 à 9 sont convertis. Il reste **8 endroits** qui
lisent une horloge dans le tick, plus les 11 gardés :

| Endroit | Pourquoi il reste |
|---|---|
| `GlucoseStatusCalculatorAimi` (3) | part avec C2.d |
| `updatePhysioLatentState$1.nowMs`, `applyTpoTickSmbCeiling` (2) | alimentent TPO, dont le double du banc ne fait rien |
| `runRecursiveBeliefResolve` (1) | décision de l'auteur : le maintien de 20 minutes du profil dominant tombe pile sur la grille de la boucle ; avec l'heure du tick il dure toujours 5 ticks, aujourd'hui 4 ou 5 |
| `InsulinActionProfiler.calculate` (1) | décision de l'auteur : avec l'heure du tick, l'indicateur de début d'action de l'observateur d'insuline change dans 29 ticks (texte seulement) |
| `resolveAndWireRbtLiveTick$1.nowMs` (1) | non fait |

Effet sur les nombres des éléments 4 à 9 : aucun bolus, débit ou durée ne change. Tous les
horodatages écrits par le tick valent maintenant exactement l'heure du tick. Une dose
bouge de 4e-5 en relatif (« IOB avec heure du dernier bolus », tick 1 : 0,141160 →
0,141167 U), parce que l'âge du dernier bolus vaut exactement 5,0 minutes dans le facteur
réfractaire.

Lectures d'horloge hors de toute liste, faute de scénario qui les exerce : le bloc de
l'auditeur, la date du système dans `WCycleEstimator` et `GestationalAutopilot`, le T3C
natif, l'âge de l'analyse de trajectoire, le rechargement des poids de
`MechanismAttentionGate`.

## 12 nonies. C2.d : conception (29/11/2026, lecture de code, rien d'exécuté)

### État caché de `GlucoseStatusCalculatorAimi`

- un cache de 30 secondes (`last`, `lastTs`), qui garde aussi un résultat vide ;
- `QuadraticFit.accelFiltered` : un filtre global au processus, jamais remis à zéro, sans
  verrou. Il avance 3 à 4 fois **dans** chaque appel (une fois par fenêtre d'ajustement), et
  non une fois par tick ;
- trois lectures d'horloge : fraîcheur de 7 minutes, date du cache, âge du cache.

La coque appelle le calculateur au moins 4 fois avant l'appel qui sert à la dose, et
l'interface, les automatisations et la montre l'appellent aussi par
`GlucoseStatusProvider`. Sur un téléphone, l'ancien état du filtre est donc presque effacé
avant l'appel utile : l'accélération est à peu près une fonction de la table courante.

**Le verrou ne voit pas l'ajustement.** Les 28 scénarios passent un statut écrit à la main
avec `bgAcceleration = 0`. Aucune différence de filtre ne peut bouger `numbers.txt`
aujourd'hui.

### Forme cible

Une fonction pure `AimiGlucoseFeatureRules.compute(lignes, poids, âge) -> paquet`, sans
horloge, sans cache, sans réglages. Le tick la calcule à partir d'une entrée
`AimiGlucoseInput(lignes, échec)` ; la coque copie la table une seule fois par tour de
boucle. Les lectures directes de la table dans le tick lisent cette entrée.

Choix du filtre, à trancher par l'auteur :

| | A. Sans état (point fixe) | B. État porté, une fois par tick | D. Pas de filtre |
|---|---|---|---|
| Principe | la valeur vers laquelle la récurrence converge sur la table courante | l'état entre dans la capture, puis dans l'état de la montre | accélération brute de la meilleure fenêtre |
| Écart avec un téléphone aujourd'hui | environ 1e-4 | environ un tick de retard | plus grand, plus bruité |
| État à transmettre | aucun | oui | aucun |

B ajouterait un retard sur l'accélération : montée détectée plus tard, et accélération
positive gardée plus longtemps au retournement. Recommandation : **A**.

### Étapes

| # | Étape | Verrou attendu |
|---|---|---|
| 1 | Tests de caractérisation de la classe actuelle | pas de changement de production |
| 2 | Scénarios dont le statut vient de la table (trace bruitée, début de montée, retournement, trou de capteur, compression, moins de 4 lignes, valeurs ≤ 39, données à 1 minute, redémarrage) | les 28 existants ne bougent pas |
| 3 | Extraire la fonction pure, comportement identique | rien ne bouge |
| 4 | Appliquer le choix du filtre | seuls les scénarios de l'étape 2 bougent |
| 5 | `AimiGlucoseInput` avec sa forme d'échec (repli sûr) | rien ne bouge |
| 6 | Le tick lit l'entrée ; 3 endroits sortent de `AimiTickTimeReadsTest` | rien ne bouge |
| 7 | Supprimer le cache, le filtre global et les doubles d'enregistrement du calculateur | rien ne bouge |

Différences sur un téléphone à faire valider : le filtre n'est plus déplacé par les appels
de l'interface ; plus de réutilisation de 30 secondes ; une seule table par tick (une
mesure arrivée pendant le tick sert au tick suivant) ; faut-il que le tick refuse lui-même
des lignes de plus de 7 minutes ; que faire si la lecture des poids échoue (aujourd'hui
1,0 en silence).

### Fait (29 et 30/11)

Décision de l'auteur : option A, filtre sans état.

- **Étapes 1 à 3** : 22 tests de caractérisation, 8 scénarios dont le statut vient de la
  table, fonction pure `AimiGlucoseFeatureRules`. Verrou : 36 scénarios, 316 ticks.
- **Étape 4, filtre sans état** : les deux fichiers de référence sont identiques à l'octet
  près. L'accélération passée au tick change de moins de 2e-3 sur une table complète, mais
  de 6 à 8 % au premier ajustement après un trou de capteur, sur un capteur neuf ou après
  des valeurs à 39 (une seule fenêtre : l'ancien filtre s'arrêtait à 1 − 0,6⁵ = 92 % de la
  valeur après les 5 appels de la boucle ; le nouveau donne la valeur entière). Aucune
  dose ne bouge sur les 316 ticks.
- **Étapes 5 à 7** : `AimiGlucoseInput` (lignes copiées une fois par tour de boucle, forme
  d'échec avec repli sûr) est un argument obligatoire de `determine_basal` ; le tick ne lit
  plus la table ; le cache de 30 secondes, le filtre global et les doubles d'enregistrement
  du calculateur sont supprimés. Verrou identique à l'octet près à chaque étape.

Différences sur un téléphone : une seule table par tick, copiée avant le calcul du TDD ;
plus de réutilisation de 30 secondes, ni dans le tick ni pour les autres appelants
(interface, `getRecentDeltas` de la coque) ; un échec de copie mène au repli sûr.

Laissé tel quel, à décider : le tick ne refuse pas lui-même des lignes de plus de
7 minutes ; un poids illisible devient 1,0 en silence ; les autres lectures de glycémie de
la coque (« Brain Boost », physio, `calculateVariableIsf`) ne passent pas par la copie
unique, car le verrou n'exécute pas `OpenAPSAIMIPlugin.invoke`.

Deux lectures RBT converties le même jour (C2.c) : l'heure passée au RBT et le maintien de
20 minutes du profil dominant.

`InsulinActionProfiler.calculate` reçoit l'heure du tick (30/11, décision de l'auteur après
mesure). Aucun nombre du verrou ne change ; 1516 lignes de texte (âges de cache à 1 ms
près, et `PKPD_OBS` : le début d'action n'est plus confirmé sur 32 ticks). Le profileur
reçoit toujours le tableau de prévision d'IOB : lui donner les vrais bolus change 170
nombres vers moins d'insuline en montée, donc ce n'est pas fait ; c'est un chantier à
part, à décider avec une mesure sur des données réelles.

Il reste 2 lectures d'horloge dans le tick, celles qui alimentent TPO.

### La date du tick pour le cycle et la grossesse (30/11)

`WCycleEstimator.estimate`, `WCycleAdjuster`, `WCycleFacade` et
`GestationalAutopilot.calculateState` reçoivent la date locale du tick
(`AimiTickTime.localDate`) ; plus de date du système sur le chemin de dose. Aucun appelant
hors du tick n'existe. Le verrou n'a bougé à aucune étape.

Cinq scénarios ajoutés : cycle sans règles, grossesse sans date de terme, grossesse à
terme, puis deux scénarios qui passent minuit (jour 28 → jour 1 du cycle ; 7 → 8 semaines
de grossesse). Verrou : 41 scénarios, 356 ticks, rejeu exact.

La capture a changé (code de parité, pas de dose) : elle ne gardait que « jours avant le
terme » sans pouvoir rendre la date au rejeu, et ne gardait pas une date de terme vide.
`AimiReplayRecorder` reçoit la date du tick, et le rejeu rend la date de terme comme date
du tick + jours.

Le fuseau du processus fuyait à deux endroits, trouvés en rejouant les scénarios avec un
autre fuseau : `CircadianMealProfileStore.hourOfDayFrom` (dans le tick, corrigé le même
jour : il reçoit le fuseau du tick) et le segment horaire de `UnifiedReactivityLearner`
(dans la coque, à faire).

### Le vrai TPO dans le banc, et la fin de C2.c (30/11)

Le banc construit le vrai `TpoOrchestrator`, à l'enregistrement et au rejeu. Un service
d'IA qui échoue s'il est appelé, des notifications en double d'effet, un cache en mémoire.
La capture a un nouveau point de lecture `tpoState` (les trois fichiers de TPO et le
drapeau « réglages changés »), noté avant chaque tick.

TPO n'agit que dans 3 des 41 scénarios existants, toujours une session « après hypo » de
45 minutes : « hypo puis rebond » et « valeurs à 39 ou moins » (niveau fort, 9 réglages
écrits, dont `OApsAIMIMaxSMB` 1,0 → 0,8), et « compression » (niveau modéré). Seul
`result.insulinReq` bouge, de −11 à −20 %, sur 8 ticks ; aucun bolus, débit ni durée.

**Limite du verrou.** Avec les réglages par défaut d'un téléphone
(`OApsAIMITpoLlmConfirmEnabled` vrai), TPO enregistre une session en attente et l'active
depuis un autre fil pendant que le tick tourne. Deux exécutions ne donneraient pas le même
résultat, donc ces trois scénarios et le nouveau scénario après hypo mettent ce réglage à
faux. Le chemin asynchrone n'est couvert par aucun scénario, et le banc arrête une session
qui le prend.

Deux scénarios ajoutés : fin d'un Boost manuel, et une session après hypo qui démarre puis
se termine. Verrou : 43 scénarios, 378 ticks, rejeu exact.

Les deux dernières lectures d'horloge du tick utilisent l'heure du tick, avec quatre
autres que le vrai TPO a fait apparaître (historique des actions, heure de retour d'une
session terminée, minutes restantes de la notification). Effet sur le verrou : aucun champ
du résultat ; dans « hypo puis rebond » la session se termine au tick 11 et non un tick
plus tard (45 minutes font exactement 9 ticks, le test est `maintenant < fin`).

**`AimiTickTimeReadsTest` n'a plus de liste « à retirer ».** Il compare avec les 11
lectures gardées exprès (télémétrie de durée, trois chargeurs de cache, `determine_basal`)
et échoue dès qu'un nouvel endroit lit une horloge dans le tick.

## 12 decies. C2.3 et C2.7 : tout ce que le tick écrit devient un effet (conception du 06/12/2026, lecture de code)

### Trois faits qui cadrent la conception

1. **Le tick n'exécute rien.** `invoke` pose `lastAPSResult` et envoie
   `EventAPSCalculationFinished` ; la boucle exécute ensuite. Toute écriture du tick a donc
   lieu avant l'exécution. Une coque qui applique les effets après le tick et avant de
   publier le résultat garde l'ordre d'aujourd'hui.
2. **La coque change encore la dose après le tick** : `holdSmbInsideLoopInterval` peut
   mettre le SMB à zéro alors que le tick a déjà écrit ses verrous et ses lignes.
3. **Une couche d'effets existe à moitié** : `effects/AimiTickEffect.kt` (`SetTbr`, `Smb`,
   `WritePref`, `LearnerUpdate`, les deux derniers inutilisés) et `AimiRecordedEffect` dans
   la capture. On l'étend, on n'en crée pas une seconde.

Ce que le verrou voit aujourd'hui : les écritures de réglages (clé et valeur), quatre
écritures en base, et le nom des effets de bord. Il ne voit pas : les écritures de
fichiers, le cache clé-valeur, les publications statiques, la mémoire statique du
prébolus, les lancements de coroutines.

### Les cinq groupes d'écritures

| Groupe | Exemples | Devient |
|---|---|---|
| A. Journaux jamais relus par une dose | journal du rapport, `AIMI_Decisions.jsonl`, lignes d'entraînement SMB, CSV du cycle, PK/PD, basal neuronal, lac Autodrive, hormonitor, télémétrie | `Record(flux, contenu)`, écrit par la coque |
| B. État porté déguisé en réglage ou en fichier | verrou du prébolus (4 clés et des tables statiques), début de poussée d'endométriose, état PK/PD appris, intentions de contexte, fichiers des apprentissages | champs de l'état porté (C2.5) ; le réglage reste un détail de persistance de la coque |
| C. Écrit et relu par le même tick | prébolus en attente, déclencheur du conseiller de repas, réglages de TPO, compteur de génération PK/PD | état de travail du tick, une seule transition à la fin |
| D. Actions sur le monde extérieur | `deleteModeNotesOnStop`, notifications, publications pour l'interface | `DbCommand`, `Notify` / `Dismiss`, `Publish`, appliqués par la coque |
| E. Travail lancé sur un autre fil | confirmation IA de TPO, auditeur externe, entraînements, entretien du corpus | `Request` en sortie, réponse en entrée d'un tick suivant |

Les commandes de l'utilisateur (déclencheur et estimation du conseiller, interrupteur de
poussée) deviennent des entrées avec un identifiant ; le tick rend `Ack(id)` et la coque
n'efface que si la commande stockée porte encore cet identifiant.

### Sortie du tick

`{ décision, état suivant, effets[] }`. Sept sortes d'effets, chacune avec un numéro de
sorte et de version : `Record`, `Notify` / `Dismiss`, `DbCommand`, `Ack`,
`SettingsOverlay`, `Request`, `Publish`. La dose reste la décision, pas un effet. Une
sorte ou une version inconnue fait refuser toute la sortie : repli sûr.

Ordre dans la coque, après la fin de l'enregistrement du tick :

1. avant de publier le résultat : l'état suivant, les `Ack`, les `SettingsOverlay`, puis
   `DbCommand` (attendu : le tick suivant doit le voir) ;
2. publier la décision ;
3. `Notify`, `Record`, `Request`, `Publish`, dans n'importe quel ordre, chacun isolé.

### TPO

Recommandé : l'état de TPO (session, grand livre, dernier retour par lot, série de
signaux, demande en attente) entre dans l'état porté ; les transitions sont des fonctions
pures du cœur ; les 17 réglages concernés sont lus à travers une seule vue « réglages +
surcouche de la session ». Sur le téléphone, première phase : la coque écrit encore la
surcouche dans les réglages de l'utilisateur, comme effets, dans l'ordre d'aujourd'hui.
Sur la montre : la surcouche reste dans l'état. La confirmation par IA devient une demande
en sortie et une réponse en entrée du tick suivant.

Décision de l'auteur à prendre (elle touche la dose au premier tick d'une session de
protection) : a) toujours attendre la réponse au tick suivant ; b) confirmer tout de suite
dans le cœur quand aucune IA ne peut être interrogée ; c) appliquer le lot de protection à
titre provisoire pendant que l'IA est interrogée.

### Journal du rapport

Lignes rendues comme `Record` ; `MealModeEdges.previous` dans l'état porté ; les compteurs
de santé agrégés par la coque avec l'heure et le fuseau du tick ; `uamModelPresent`
devient une entrée ; plus de coroutine ni de lecture du fuseau du système dans le moteur.

### Étapes (un commit chacune)

| Étape | Contenu | Verrou |
|---|---|---|
| E0 | Le verrou voit les écritures de fichiers, le cache clé-valeur et l'identifiant des notifications | seulement de nouvelles lignes |
| E1 | Vocabulaire des effets, collecteur dans l'état de travail, applicateur vide dans la coque, champ dans la capture | rien ne bouge |
| E2 | Journal du rapport en `Record` ; `uamModelPresent` en entrée | contenu des fichiers égal |
| E3 | Lignes de télémétrie et d'entraînement en `Record` | contenu des fichiers égal |
| E4 | Entraînements et entretien du corpus en `Request` | résultats inchangés |
| E5 | Notifications en `Notify` / `Dismiss` | résultats inchangés |
| E6 | Verrou du prébolus dans l'état porté ; plus d'objet statique | écritures de réglages égales en clé, valeur et ordre |
| E7 | Commandes du conseiller de repas en entrée + `Ack` | écritures égales |
| E8 | `deleteModeNotesOnStop` en `DbCommand` | écritures en base égales |
| E9 | Petites clés : début de poussée, état PK/PD, migration du rythme | une ligne quitte le tick 0 |
| E10 | TPO : vue avec surcouche, fichiers vers l'état, réglages en effets, IA en demande et réponse, Boost en commande | les scénarios TPO ne bougent pas |
| E11 | Intentions de contexte en entrée | ligne égale |
| E12 | Auditeur externe en demande et réponse ; publications en `Publish` | nouveau scénario |
| E13 | Test de garde : pendant le tick, toute écriture de réglage, de fichier, de base, toute notification et tout lancement de coroutine lève une erreur, avec la liste explicite de ce qui reste | nouveau test |

Avant la première tranche Rust (T1) : E1 est obligatoire, E0 et E2 à E5 recommandés.
Avant T2 : E5. Avant T3 : E6 à E8. Avant T6 : E9 à E12. Les fichiers des apprentissages
restent avec C2.9.

### Fait le 06/12/2026 : rattrapage, puis E0 à E2

Rattrapage : le journal du rapport utilise le fuseau du tick ; les trois champs d'ISF de
`WCycleBelief` sont dans la comparaison exacte de l'état, et `AimiExactSnapshotFieldsTest`
échoue si un champ est oublié ; scénarios ajoutés pour l'ovulation (ovulation → phase
lutéale à minuit) et pour un CSV du cycle illisible (jumeau hors de la liste rejouée :
toutes les doses égales au bit près) ; TPO désactivé dans « hypo puis rebond ». Verrou :
44 scénarios, 386 ticks, rejeu exact.

- **E0** : le verrou imprime `fileWrite[n]` (opération, fichier, longueur, empreinte du
  contenu), `keyValueWrite[n]` et `notification[n]` avec l'identifiant. 4351 lignes
  ajoutées, aucune retirée. L'identifiant aléatoire de la session TPO est masqué avant
  l'empreinte. Un seul écrivain d'un autre fil : `basal_ml_training_state.json`.
- **E1** : `AimiTickEffect.Output` avec huit sortes (Record 1, Notify 2, Dismiss 3,
  DbCommand 4, Ack 5, SettingsOverlay 6, Request 7, Publish 8), toutes en version 1 ;
  forme sérialisable `AimiTickEffectWire` ; collecteur dans `AimiTickWorkingState` ;
  les effets reviennent avec le résultat du tick (`AimiTickOutcome`, depuis l'étape H) ; applicateur `AimiTickEffectApplier` dans la coque (avant le
  résultat : Ack, SettingsOverlay, DbCommand ; puis le reste dans l'ordre de la liste).
  Une sorte ou une version inconnue fait refuser toute la sortie : repli sûr. Champ
  `tickEffects` dans la capture, version de schéma inchangée.
- **E2** : le tick rend des `Record` (`ReportBolusIntent`, `ReportMealModeStart`,
  `ReportHealth`) et la coque les écrit. Contenu des trois fichiers identique sur les 386
  ticks (mêmes longueurs, mêmes empreintes) ; seul l'ordre des écritures dans un tick
  change. `AimiCausalState.reportMealModesActive` remplace `MealModeEdges`.
  `uamModelPresent` est un argument obligatoire de `determine_basal`.

Différences sur un téléphone causées par E2 : les lignes du journal sont mises en file
après la publication du résultat ; le simulateur de SMB n'écrit plus dans le journal ; une
vérification du modèle UAM qui échoue donne « présent » et est journalisée.

### Fait le 06/12/2026 : E3 à E5

Preuve à chaque passe : sur les 386 anciens ticks, l'ensemble des lignes `fileWrite`
(opération, fichier, longueur, empreinte) est identique tick par tick ; seul l'indice
bouge. Aucune ligne `result.*` ne bouge ; `texts.txt` est identique à l'octet près.

- **E3** : enregistrements pour la ligne de décision du tick, les lignes d'entraînement SMB
  (`oapsaimiML2_records.csv`, `oapsaimi2_records.csv`), la ligne PK/PD,
  `basal_adaptive_records.csv` et `autodrive_dataset.csv`. Le tampon des lignes SMB reste
  dans le moteur comme état porté. Un tick qui échoue en route rend quand même les lignes
  déjà préparées (testé).
- **E4** : demandes `TrainSmbModel`, `TrainBasalModel`, `ArchiveCensoredSmbCorpus`,
  `RemoveBadDayFromSmbCorpus`, `SmbCorpusDeleteNote`. La fenêtre « mauvais jour » utilise
  l'heure et le fuseau du tick. Le code d'entretien du corpus est dans
  `AimiSmbCorpusMaintenance`.
- **E5** : `Notify` / `Dismiss` pour le risque d'hypo, le jour de cycle, le prébolus non
  délivré, l'avertissement de trajectoire, l'avis et l'alarme de repli sûr. Le texte est
  encore construit par le tick. Nouveau scénario « jour de cycle après la longueur
  moyenne ». Verrou : 45 scénarios, 394 ticks, rejeu exact.

Restent dans le tick après E5 :

| Quoi | Pourquoi |
|---|---|
| export hormonitor, `AimiLoopTelemetry` | événement non sérialisable, export absent du banc, et les lignes de phase servent à situer un tick bloqué |
| deux lignes tardives de l'auditeur | E12 |
| fichiers d'état des apprentissages, `tpo/*` | C2.9 et E10 |
| confirmation IA de TPO, auditeur externe, chargements de cache, `AimiSmbComparison.compare` | E10, E12, C2.4 |
| `TpoNotifications`, `emergencySos.evaluate` | E10, E12 |
| `deleteModeNotesOnStop`, écritures de réglages | E6 à E10 |

**Le CSV du cycle (décision de l'auteur, 06/12).** L'écriture de `oapsaimi_wcycle.csv`
sort aussi du tick : flux `CycleRow`, écrit par la coque avec le même code, octets égaux
sur tous les ticks. « | CSV FAIL » quitte le texte de la raison ; la coque compte
`WCYCLE_CSV_FAIL` dans le journal du rapport quand l'écriture échoue, une fois par tick au
plus. Le tick n'apprend plus rien d'aucune écriture. Le scénario jumeau au CSV illisible
est dans la liste rejouée : le rejeu nourrit le tick depuis la capture seule, et la coque
du rejeu reçoit la liste des fichiers illisibles. Verrou : 46 scénarios, 402 ticks. Ce
compteur arrive maintenant avant les compteurs propres au tick et non après ; à un vidage
de 30 minutes il peut être en avance d'un tick sur `TICK`.

Différences sur un téléphone : ces écritures, lancements et notifications ont lieu après
la publication du résultat ; deux demandes d'entraînement du basal dans un même tick
s'enchaînent, et la seconde est le plus souvent ignorée ; un échec d'écriture de la ligne
de décision est journalisé par la coque et n'ajoute plus de ligne d'erreur dans la
console du résultat.

### Fait le 08/12/2026 : audit des retards, puis H, E6, E7, E8

**Règle de l'auteur (06/12).** Un retard dans ce qui alimente une décision de dose n'est
pas souhaité. Pour chaque écriture déplacée, on nomme ses lecteurs et on s'arrête si une
entrée de décision arrive plus tard qu'avant.

**Audit de E0 à E5 (lecture de code).** Aucune entrée de dose n'arrive un tick plus tard.
Le compteur d'échec du CSV du cycle n'a que le rapport comme lecteur. Seuls les deux
démarrages d'entraînement (SMB, basal) partent quelques millisecondes plus tard, après la
publication du résultat ; ils étaient déjà asynchrones. Accepté par l'auteur. Les
écritures restent avant la lecture du résultat par la boucle, donc avant la pompe.

**H. Les effets reviennent avec le résultat.** `determine_basal` rend
`AimiTickOutcome(result, effects, context)`. Le champ partagé `tickHandoff` et
`effectsAfterTick` sont supprimés : un second fil ne peut plus faire perdre ses effets au
tick réel. Aucune ligne du verrou n'a bougé.

**Banc.** Une lecture de fond qui attend le tick ne conclut plus à un blocage après 5 s si
le fil du tick travaille (échec vu une fois sous la charge de la CI complète, non
reproduit). Le banc sait recréer le moteur au milieu d'un scénario (`restartBeforeTicks`),
et sa base supprime et enregistre vraiment.

**E6. Le verrou du prébolus dans l'état porté.** L'objet global `LegacyPrebolusMemory`
devient `LegacyPrebolusLatch`, tenu par `AimiCausalState`. Aucune ligne du verrou n'a bougé.

**E7. La commande du conseiller de repas en entrée.** `AimiMealAdvisorInput`, lue une fois
par la coque juste avant le tick ; seize lectures du tick passent par la copie
`work.mealAdvisor`. Le tick demande l'effacement par un `Ack` qui porte l'identifiant de
la commande ; la coque l'applique avant de publier le résultat, seulement si la commande
stockée est encore la même. Dans le verrou : un déplacement d'indice de deux écritures de
préférences, dans un tick.

**E8. La suppression des notes à l'arrêt en commande.** `DbCommand("deleteModeNotesOnStop")`,
appliquée par la coque avant la publication du résultat, donc avant la lecture des notes
du tick suivant. Aucune ligne existante du verrou n'a bougé.

Verrou : 55 scénarios, 449 ticks, rejeu exact. Les changements de comportement décidés par
l'auteur ce jour sont dans la section 13.

**Reste ouvert pour l'auteur.** Garder ou non le déclencheur du conseiller quand le tick
finit en erreur ou que la boucle annule le SMB pour l'intervalle minimal (aujourd'hui : il
est effacé). La règle de redémarrage du premier prébolus ne couvre pas le second (P2) ;
à décider.

### Fait le 09/12/2026 : P2 et conseiller, relevé du banc, E9

**Décisions de l'auteur (09/12).** Le second prébolus après un redémarrage et la règle du
conseiller de repas sous l'intervalle minimal de la boucle : voir la section 13. SOS
d'urgence : il tournera dans la coque juste avant le tick. Confirmation TPO par le modèle
de langage : la réponse sera une entrée du tick suivant. Auditeur externe : verdict
consultatif. Boost interrompu par une hypo et TPO évalué jusqu'à trois fois par tick :
gardés tels quels pour le portage.

**Le banc sépare les écritures du tick de celles de la coque.** Trois relevés par tick :
avant le tick, juste après son retour, après les étapes de la coque. `AimiTickOwnWritesTest`
tient la liste de ce que le tick écrit encore lui-même ; elle ne peut que raccourcir (un
ajout et une entrée disparue font tous deux échouer le test).

**E9. Les fichiers d'état des apprenants.** `BasalLearner`, `WCycleLearner`,
`CircadianMealProfileStore` et `SensitivityRatioEstimator` rendent le texte de leur état ;
le tick l'émet comme `Record` au point de l'ancienne écriture et la coque écrit le même
fichier avant de publier le résultat (`STATE_STREAMS`, appliqués dans `applyBeforeResult`).
La mise à jour en mémoire n'a pas bougé. Sur les 462 anciens ticks, l'ensemble des
écritures est identique ; seuls des indices ont bougé.

Reste dans le tick (liste du test, 25 entrées) : les trois fichiers de TPO, son historique,
ses trois notifications, ses onze clés de réglage, les cinq clés du verrou du prébolus,
`aimi_context_storage`, `aimi_pkpd_pace_migrated`. Laissés hors de cette étape :
`ContextManager.saveToStorage` (les écrans écrivent la même préférence) et le début de
poussée d'endométriose (relu dans le même tick, écrit aussi par un observateur).

Verrou : 60 scénarios, 493 ticks, rejeu exact.

**La garde du rejeu, vérifiée et corrigée (09/12).** Le rejeu ne comparait pas les effets
du tick : un scénario dont l'ISF statique du profil manquait au rejeu restait « exact ».
Corrigé : `AimiReplayDiff` compare les effets (genre, ordre, contenu) ; l'ISF statique du
profil est dans la capture (`AimiReplayArguments.profileStaticIsfMgdl`) ; le banc remet à
zéro les valeurs globales du processus avant chaque session (`AimiRigProcessStatics`) ;
`AimiReplayLeftoverTest` garde les deux points. 60 scénarios exacts, effets compris. Le
verrou de dose n'a pas bougé.

**Entrées du tick encore hors de la capture.** Le reste de `IsfSourceTelemetry`,
`CommandedIsf.lastPreFloorMgdlPerU`, la ligne `PEAK_GOV` de `PkpdTickTelemetry`, le
fournisseur de confiance UAM et son prédicteur (`AimiUamHandler`), les deux caches de
l'auditeur, `ThermalDataCache`. Le fournisseur de confiance UAM atteint le débit, les
unités et la glycémie finale ; le banc n'en installe pas, donc tous les scénarios
tournent avec une confiance de 0 alors que le défaut du réglage est 0,5. À corriger : en
faire une entrée du tick, capturée (le verrou sera réécrit sur presque tous les scénarios).
Les écritures de fichiers de la coque et le texte de session TPO ne sont pas comparés au
rejeu.

### Fait le 09/12/2026 : la confiance UAM devient une entrée

La coque lit `AimiUamHandler.confidenceOrZero()` une fois avant le tick et la passe en
argument (`uamConfidence`, dans la capture). Les seize lectures du tick utilisent cette
valeur ; le banc échoue si le tick interroge encore le fournisseur global. Sur un
téléphone la valeur est la même qu'avant ; seule différence : un réglage modifié pendant
un tick ne donne plus deux valeurs dans le même tick.

Phase 1, banc à 0 : verrou inchangé à l'octet. Phase 2, banc au défaut du réglage (0,5) :
verrou réécrit. Sur les 60 scénarios : aucun SMB ne change (152,353 U demandés avant et
après), `insulinReq` et `variable_sens` inchangés, `eventualBG` plus haut sur 79 ticks de
26 scénarios (+1 à +86 mg/dL, jamais plus bas), et un seul tick change de dose (« table
status, noisy trace », tick 0 : Autodrive V3 s'engage, basale temporaire de 3,0 U/h sur
30 min). Aucune protection n'apparaît ni ne disparaît. Deux jumeaux gardent ce scénario à
0,0 et à 1,0. Verrou : 62 scénarios, 509 ticks.

**Entrée encore hors de la capture, la plus importante.** Le tick appelle lui-même le
modèle UAM (`AimiUamHandler.predictSmbUam`) par un prédicteur global. Le banc n'en
installe pas : le SMB du modèle vaut 0 dans tous les scénarios, et sa sortie n'est pas
dans la capture. À traiter avant la tranche Rust qui porte le modèle.

### Fait le 09/12/2026 : l'appel du modèle UAM est dans la capture

**Quatre appels de modèle dans le tick** (lecture de code) :

| Modèle | Où | Sur une installation neuve |
|---|---|---|
| UAM livré (`modelUAM.tflite`, 18 valeurs) | `calculateSMBFromTflite` → `AimiUamHandler.predictSmbUam`, depuis `decideUamPostHypoSmb` et `neuralnetwork5` | présent et exécuté : installé au démarrage dans `Documents/AAPS/ml` |
| Affinage SMB (`AimiSmbTrainer.refine`, réseau Kotlin, 21 valeurs) | `neuralnetwork5` | pas de poids, entrée inchangée |
| Moteur Rust (`AimiMlTick`, `plugins/ml`, fichier `.aimi`) | argument `mlTick` | inférence désactivée par défaut |
| Basale (`BasalNeuralLearner`, 16 valeurs) | décision de basale universelle, facteur T3C | pas de modèle, facteur heuristique |

**Fait.** Le prédicteur UAM est un argument du tick (`uamPredictor`), lu une fois par la
coque ; le tick ne lit plus le crochet global, et le banc échoue s'il le fait. La capture
garde les appels (`AimiReplayCapture.uamCalls` : valeurs demandées, réponse, texte) ; le
rejeu rend les réponses dans l'ordre et signale toute différence de valeurs ou de nombre
d'appels (`AimiTickDiff.uamCallDifferences`). Verrou inchangé à l'octet, 62 scénarios
exacts. `AimiUamModelCallTest` prouve la tuyauterie avec un modèle de test.

**Écart connu.** Le banc tourne sans modèle UAM (réponse 0) alors qu'un téléphone exécute
toujours le modèle livré. Aucune liaison JVM n'exécute TFLite ni le moteur Rust dans les
tests hôte. Le dossier `tfliteParity` contient 67 vecteurs de référence du modèle livré,
mesurés sur arm64 (x86_64 ne donne pas les mêmes bits : 18 identiques sur 67). Décision de
l'auteur attendue.

### Fait le 09/12/2026 : le modèle UAM est une fonction pure

Décision de l'auteur (option A) : le banc exécute le modèle livré, comme un téléphone.

**Fait.** `modelUAM.tflite` est réécrit en fonction pure, 18 valeurs en entrée, 1 en
sortie, sans fichier ni interpréteur : `UamPureModel` (Kotlin, commonMain de
`:plugins:aps`, paquet `openAPSAIMI.uam`) et la crate `aimi-uam` (Rust, `no_std`, sans
dépendance, sans `unsafe`). Les tables de poids sont les octets des tenseurs du fichier
livré ; un test les retrouve dans le fichier, des deux côtés. `UamPurePredictor` met autour
les mêmes étapes que les téléphones, avec les mêmes fonctions partagées (entrée non finie
mise à 0, `doseFromRaw`). La crate est dans l'espace de travail `rust/aimi-ml` mais aucune
autre crate n'en dépend : la bibliothèque `libaimi_kernel` est la même à l'octet (somme de
contrôle comparée avant et après, cible simulateur iOS).

**Ordre des opérations, celui des noyaux arm64 de TensorFlow Lite 2.4.0.** Couches 1 et 2
(au moins 4 sorties et 4 entrées) : quatre sommes partielles par multiplication-addition
fusionnée, le reste de la ligne dans les dernières voies, puis `(v0 + v1) + (v2 + v3)`, puis
le biais. Couches 3 et 4 : une seule somme fusionnée dans l'ordre, puis le biais. La
multiplication-addition fusionnée est refaite en `Double` avec un seul arrondi, donc mêmes
bits sur JVM, Android, iOS et microcontrôleur.

**Le banc.** Par défaut un scénario exécute le modèle livré et `uamModelPresent` vaut
`true`, comme sur un téléphone (avant : aucun modèle, `false`). Chaque scénario a un
jumeau « twin, no UAM model » qui garde le chemin sans fichier modèle : ces 62 jumeaux
sont égaux à l'octet au verrou d'avant. Le rejeu rend toujours les réponses enregistrées,
il ne recalcule pas. Verrou : 124 scénarios, 1018 ticks.

**Effet sur le verrou** (62 scénarios avec modèle, contre le verrou d'avant) : 8 scénarios
changent de dose, sur un tick chacun (SMB de 0,02 à 0,05 U en plus sur cinq, 0,025 U en
moins sur trois) ; 6 autres ne changent que `insulinReq` ; les autres ne changent que de
texte ou pas du tout. Total des SMB demandés : 152,672 U → 152,804 U. Aucune basale
temporaire ne change, aucun `eventualBG` ne change. Aucun tick ne donne plus d'insuline
sous 100 mg/dL ou en baisse, aucun arrêt bas ni basale à zéro ne disparaît. Verrou
réécrit, à valider par l'auteur avant le commit.

**Prouvé.** Les 67 vecteurs de `tfliteParity` au bit près, en Kotlin (JVM et simulateur
iOS) et en Rust (arm64 et x86_64). Kotlin, Rust et une référence exacte en fractions donnent
le même mot sur 2000 entrées réalistes.

**Mesuré hors dépôt le même jour.** Les 67 vecteurs couvrent mal le modèle (entrées de -2 à
2). TensorFlow Lite 2.4.0 arm64 (bibliothèque du simulateur iOS du dépôt, même commande
que `build-uam24-sim-arm64.sh`) a donc été exécuté sur 8327 entrées synthétiques : 4000
réalistes (glycémie 39 à 401, pas par milliers), 2000 larges, des grilles, des cas limites
et 2040 passages par zéro de chaque neurone. Référence et crate Rust : 8327 sur 8327 au bit
près. Chaque neurone et la dernière étape sont vus des deux côtés. Ces vecteurs ne sont pas
encore dans les tests du dépôt.

**Pas prouvé.** La bibliothèque de l'iPhone réel et celle d'Android n'ont pas été exécutées
sur ces 8327 entrées (Android : les 67 vecteurs seulement). Le Kotlin n'a pas été exécuté
sur ces 8327 entrées. Rien n'a été exécuté sur la cible de la montre. TensorFlow Lite
x86_64 ne donne pas les bits d'arm64 (18 vecteurs identiques sur 67, écart maximal
56 ULP) : la fonction pure suit arm64, ce que les téléphones exécutent ; un émulateur
x86_64 changera donc de bits au passage. Les téléphones appellent toujours
TensorFlow Lite : le passage à la fonction pure est une étape suivante. Le texte du motif
diffère aussi : la fonction pure n'écrit pas la ligne d'état du fichier modèle.

### Fait le 09/12/2026 : les téléphones appellent la fonction pure

Décision de l'auteur : un seul cœur, les mêmes données sur le téléphone et sur la montre.
Android et iOS quittent donc TensorFlow Lite pour `UamPureModel`.

**Fait.** `OpenAPSAIMIPlugin`, `DetermineBasalAimiEngine` et `DualEngineSimulator` passent
`UamPurePredictor` au tick. Le tick reçoit toujours le modèle par son argument
`uamPredictor`, et la capture garde `uamCalls`. `AimiUamHandler` ne porte plus de
prédicteur installé : il ne reste que la confiance UAM. Les étapes autour de l'appel
(entrée non finie mise à 0, `doseFromRaw`) n'existent plus qu'une fois, dans
`UamPurePredictor`.

**Retiré.** `AimiModelHandler` (Android), `IosUamPredictor` (iOS), l'installation du
fichier modèle (`AimiUamModelInstall` et ses trois versions), la ressource
`/aimi/modelUAM.tflite` de l'application Android, la notification iOS « modèle manquant »,
16 textes devenus inutiles, et les tests de tout cela. Le fichier déjà posé dans
`Documents/AAPS/ml/modelUAM.tflite` sur les téléphones n'est ni lu ni effacé.

**Chemin « pas de modèle » retiré.** Le modèle est dans le code, il ne peut plus manquer.
L'argument `uamModelPresent` du tick est retiré, avec le compteur « modèle manquant » que
le tick écrivait pour le journal du rapport. Le type `UAM_MODEL_MISSING` reste, pour relire
les lignes des jours passés. Le champ `uamModelPresent` reste dans la capture, écrit à null,
pour relire les anciennes captures ; le rejeu ne s'en sert pas. Les 62 jumeaux
« twin, no UAM model » sont retirés. Verrou : 62 scénarios, 509 ticks. Les deux fichiers du
verrou sont le début exact, à l'octet, des fichiers d'avant (blocs des jumeaux coupés,
aucune ligne ajoutée), et le verrou passe sans réécriture.

**Texte du motif sur le téléphone.** Les lignes sur le fichier disparaissent : l'état du
fichier modèle à chaque appel, « Model loaded », « Cache HIT », « Model file not found »,
« UAM model unavailable », « TFLite execution failed ». Il reste la ligne des entrées
remplacées, et « UAM executed » ou « Result not usable ».

**Prouvé.** Les 8327 vecteurs de vérité sont dans le dépôt
(`plugins/aps/src/tfliteParity/uam_truth_vectors.txt`, entrées synthétiques). Le Kotlin
donne 8327 sur 8327 au bit près sur la JVM, sur le test hôte Android et sur le simulateur
iOS arm64 ; le Rust aussi, sur le Mac arm64. Sur le simulateur iOS, la bibliothèque
TensorFlow Lite C 2.4 encore liée au binaire de test redonne elle aussi les 8327 mots du
fichier. Le test replié des 2000 entrées réalistes est retiré : le nouveau test le couvre.

**Pas prouvé.** Rien n'a tourné sur un vrai téléphone, ni Android ni iPhone. La
bibliothèque TensorFlow Lite d'Android n'a été comparée que sur les 67 vecteurs. Le Rust
sur x86_64 n'a pas été exécuté ici sur les 8327 lignes (la CI Rust le fera). Un émulateur
x86_64 change de bits : TensorFlow Lite x86_64 ne donnait pas les bits d'arm64, la fonction
pure donne partout ceux d'arm64. Rien n'a tourné sur la cible de la montre.

**Câblage TensorFlow Lite : laissé en place ce jour-là, retiré le 10/12/2026** (section
suivante). Le 09/12, plus aucun code de l'application n'appelait TensorFlow Lite ; seul le
test iOS `UamTfliteIosParityTest` l'appelait encore, comme référence.

### Fait le 10/12/2026 : le câblage TensorFlow Lite est retiré

**Vérifié avant.** Recherche de `org.tensorflow`, `tflite`, `TfLite`, `litert` dans les
sources principales de tous les modules, Android et iOS : il ne reste que des noms et des
commentaires, aucun appel.

**Retiré.** Les trois dépendances `org.tensorflow` de `:plugins:aps` ; le cinterop `tflite`
(`tflite.def`, `uam_tflite.h`) et les options de lien dans `plugins/aps` et `ios/shell` ;
dans le projet Xcode, l'archive `libtensorflow-lite.a`, `-force_load`, `-lc++`,
`-framework CoreFoundation`, le réglage `AAPS_TFLITE_KIND`, la construction de l'archive et
la copie de `modelUAM.tflite` dans l'application ; les scripts `uam24` de `tfliteParity`
(`build-uam24-*.sh`, `check-uam24-*.sh`, `run-uam24-x64.sh`, `uam24-common.sh`,
`uam24_runner.c`) et leurs étapes dans `ios-ci.yml` ; la référence iOS `IosUamTflite` et son
test `UamTfliteIosParityTest`, qui avaient besoin de la bibliothèque C.

**Gardé.** Le dossier `tfliteParity` garde son nom. Il contient `modelUAM.tflite` (origine
des poids), `vectors.txt`, `uam_truth_vectors.txt`, et les tests purs `UamPureModelTest` et
`UamTruthVectorsTest`, qui tournent toujours sur la JVM, sur le test hôte Android et sur le
simulateur iOS. Les trois tables de mesure `android-arm64.txt`, `android-x86_64.txt` et
`x64-against-arm64.txt`, que plus rien ne lisait, sont supprimées (elles restent dans
l'historique git ; l'écart arm64 / x86_64 est écrit plus haut : 18 sur 67 égaux, 56 ULP au
plus). Les vecteurs ne peuvent plus être refaits depuis ce dépôt : les scripts qui
construisaient TensorFlow Lite 2.4.0 sont dans l'historique git (commit `7d715077b0` et
avant).

**Noms.** Dans le tick, `calculateSMBFromTflite` devient `calculateSMBFromUamModel` et
`tfliteU` devient `uamModelU` ; les lignes du journal ML disent « UAM model value » au lieu
de « TFLite value ». Aucun nom écrit dans un fichier ne change : champs de la capture,
valeurs du journal, clés de réglage, colonnes CSV, `tfliteMaeU` du registre des modèles.

**Le modèle est obligatoire dans le tick.** L'argument `uamPredictor` de `determine_basal`
n'accepte plus null, et le code qui traitait null est retiré. Une ancienne capture sans
`uamCalls` se lit toujours ; son rejeu appelle la fonction pure, avec une note (avant : pas
de modèle, donc 0).

### Différences sur un téléphone, à faire valider

Les réglages sont écrits après le tick et non au milieu ; un déclencheur du conseiller
posé pendant le tick survit au tick suivant au lieu d'être effacé ; la confirmation de TPO
arrive au tick suivant ; le verdict de l'auditeur externe ne peut plus modifier un résultat
déjà rendu ; les notifications arrivent quelques millisecondes plus tard ; une ligne peut
être perdue si le processus meurt entre le retour du tick et l'application des effets.
Par défaut, un tick qui échoue en route remet les effets déjà collectés, et ils sont
appliqués, comme aujourd'hui.

Depuis le 09/12/2026, le modèle UAM répond toujours : un téléphone dont le fichier modèle
manquait ou ne se lisait pas recevait 0 du modèle, il reçoit maintenant sa valeur. Le
texte du motif n'a plus les lignes sur le fichier modèle.

## 13. Modifications d'AIMI à reporter

Toute modification du chemin de dose faite en Kotlin pendant le portage est notée ici,
pour être reportée dans le cœur Rust.

| Date | Commit | Paquet | Ce qui change | Tranche concernée | Reporté |
|---|---|---|---|---|---|
| 2026-12-05 | 4cd70376ee (fusion de kmp-aimi-PluginLM) | `wcycle`, `DetermineBasalAIMI2` | L'ISF de la phase du cycle (`EndocrineAmplitudeGovernor.productionAmp(belief, ISF)`) multiplie `variableSensitivity` quand WCycle est actif et appliqué (pas en ombre). Le plancher de stress passe après et garde le dernier mot. Le verrou de dose a été réécrit : seuls les scénarios « cycle, mode with no bleeding » et « cycle day changes at midnight » changent (`variable_sens`, `eventualBG`). | C2 (verrou de dose) | non |
| 2026-12-05 | 4cd70376ee (même commit) | `wcycle`, `physio` | Ovulation : `WCycleDefaults.baseMultipliers(OVULATION)` passe de 1,05/1,05 à 1,0/1,0 et `icMultiplier(OVULATION)` de 1,05 à 1,0, donc un peu moins d'insuline en ovulation. `PhysiologicalPhaseClassifier.isFemaleCycleHormonal` n'est vrai que pour la phase lutéale. Aucun scénario du verrou ne couvrait l'ovulation à cette date. | C2 (verrou de dose) | non |
| 2026-12-05 | edbabe8ee6 | `wcycle` | `WCycleFacade.infoAndLog` ne remet plus les facteurs de basal et de SMB à 1,0 quand le CSV du cycle ne peut pas être écrit. Sur un téléphone où ce CSV ne s'écrivait jamais, les facteurs s'appliquent maintenant. | C2, écritures en effets | non |
| 2026-12-06 | 68f2bd3af1 | `recursive`, `effects` | L'interrupteur d'ombre du RBT est supprimé (`BooleanKey.OApsAIMIRecursiveBeliefShadow`, retiré). `decideRbtLiveTick` et `decideRecursiveBeliefResolve` tournent toujours, `includeShadowLeaves` vaut toujours vrai. Rien ne change avec le réglage par défaut. La structure de réglages du cœur Rust ne doit pas porter cette clé. | réglages (C2.2) | non |
| 2026-12-05 | 4703ac5bb1 et fusion 6ec364301e | `report`, `DetermineBasalAIMI2` | Pas une modification de dose, mais une nouvelle sortie du tick : le journal du rapport (`ReportJournal`) est écrit depuis le tick (intention de bolus, modes repas, compteurs de santé), avec son propre état (`MealModeEdges`, `HealthCounters`) et une vérification de fichier (`AimiUamHandler.isModelPresent`). À transformer en effets rendus par le tick. | C2, écritures en effets | non |
| 2026-12-08 | commit « steps H, E6-E8 » (E7) | `effects`, `OpenAPSAIMIPlugin` | La commande du conseiller de repas est lue une seule fois avant le tick. Une commande écrite par l'écran pendant un tick n'est plus vue ni effacée par ce tick ; le tick suivant la traite entière. Scénario « meal advisor commands written during ticks ». | entrées du tick | non |
| 2026-12-08 | commit « steps H, E6-E8 » (E7) | écran du conseiller | `AimiMealAdvisorScreen.confirmInjection` écrit les glucides, puis l'heure, puis le déclencheur en dernier. | hors cœur (coque) | sans objet |
| 2026-12-08 | commit « steps H, E6-E8 » (E7) | `comparison` | Un tick simulé (`DualEngineSimulator`) ne reçoit ni le déclencheur ni l'estimation du conseiller et n'applique pas les `Ack` ni les `DbCommand`. | coque du simulateur | sans objet |
| 2026-12-08 | commit « steps H, E6-E8 » (E8) | `database`, `effects` | La suppression à l'arrêt ne touche plus que les événements de type note (`deleteLastEventOfTypeMatchingKeyword`), et non la ligne la plus récente de n'importe quel type. Scénario « stop note does not delete a cannula change ». Aucun champ du résultat ne diffère entre les deux règles sur le verrou. | coque (commande de base) | sans objet |
| 2026-12-08 | commit « steps H, E6-E8 » (E6) | `effects` | Après un redémarrage, le premier prébolus (P1) est tenu pour déjà tiré quand l'heure du dernier prébolus gardée dans les préférences est postérieure au début de la note (`LegacyPrebolusLatch.restoreFirstPrebolusFromStore`), seulement si ce moteur n'a encore tiré aucun prébolus. Un prébolus décidé mais non confirmé en base reste reporté comme avant. Scénario « restart inside the prebolus window ». | état porté (C2.5) | non |
| 2026-12-09 | 543dd6c8fd et sa fusion | `advisor/gestation`, `effects`, `DetermineBasalAIMI2` | Mode grossesse : courbe continue par semaine (plus de saut à 8 et 12 SA) ; arrêt seul plus de 14 jours après le terme et date à plus de 280 jours refusée (facteur 1,0) ; cible plafonnée à 100 mg/dL sauf cible temporaire ou cible relevée par la protection ; Max SMB, Max SMB glycémie haute et Max IOB multipliés par le facteur (borné 0,85–1,8) ; ISF dynamique divisé seulement par la part du facteur que la TDD ne montre pas encore (nouveau réglage `OApsAIMIPregnancyPreTdd`) ; le doublement de la basale du PAI exige un mode appliqué et passe à ×0,85 avec plus de 5 % de bas. Verrou réécrit : seuls les trois scénarios de grossesse changent ; « upper limit of the weeks » prend la date 2026-02-24 (42 SA, dernier jour appliqué). Les champs `tirBasal3InRange` et `tirBasal3Above` sont retirés du tick, gardés à null dans `AimiTirWarmupDto`. | C2 (verrou de dose), réglages (C2.2) | non |
| 2026-12-09 | 543dd6c8fd (auteur) | `advisor/gestation`, `effects`, `DetermineBasalAIMI2` | Mode grossesse. Il ne s'applique que si l'interrupteur est actif ET la date du terme valide, entre 280 jours avant et 14 jours après. Facteur f par semaine d'aménorrhée, en lignes droites : 0–7 : 0,95 ; 9–12 : 0,85 ; 14 : 1,0 ; 28 : 1,4 ; 36 : 1,8 ; 38–42 : 1,7. Profil : basale × f, ISF ÷ f, CR ÷ f. ISF dynamique ÷ `clamp(f / (TDD7j / TDD d'avant la grossesse), 1, f)`, ou ÷ f sans cette TDD (nouvelle clé `DoubleKey.OApsAIMIPregnancyPreTdd`, lue dans le tick). MaxIOB, MaxSMB et MaxSMB hyper × `clamp(f, 0,85, 1,8)`. Cible plafonnée à 100 mg/dL sauf cible temporaire ou cible relevée par protection. Basale TDD : × 0,85 si plus de 5 % sous 65 sur 3 jours, sinon × 2,0 ou × 1,8 selon le temps au-dessus de 100 ou 140 sur la dernière heure, sinon par heure (1,4 / 1,6 ; lune de miel 1,2 / 1,4). Verrou : trois scénarios de grossesse changent, aucun autre. | C2 (verrou de dose), réglages (C2.2) | non |
| 2026-12-09 | commit « second prebolus, advisor hold, E9 » | `effects`, `keys` | Après un redémarrage, le second prébolus (P2) est tenu pour déjà tiré d'après sa propre heure gardée (`AimiLongKey.LastLegacySecondPrebolusTime`, écrite quand P2 part avec plus de 0 U). Un second prébolus décidé mais non confirmé en base reste reporté. Scénario « restart after the second prebolus ». | état porté (C2.5) | non |
| 2026-12-09 | commit « second prebolus, advisor hold, E9 » | coque (`AimiLoopIntervalHold`) | Quand la boucle annule le SMB d'un tick pour l'intervalle minimal entre SMB et que ce tick avait calculé un bolus du conseiller de repas, la coque n'applique pas l'effacement du déclencheur : le tick suivant rejoue la commande. Le tick le signale par un `Ack` de nom distinct (`mealAdvisor.triggerAfterBolus:<id>`) ; les deux autres consommations (levée du plafond SMB sans bolus du conseiller, refus) gardent `mealAdvisor.trigger:<id>` et sont toujours effacées. Après une erreur du tick, rien ne change. Scénarios `mealAdvisorRunHeldByLoopInterval`, `mealAdvisorLimitLiftHeldByLoopInterval`, « meal advisor command with a small estimate ». | coque (application des effets) | sans objet |
| 2026-12-09 | commit « les téléphones appellent la fonction pure » | `uam`, `OpenAPSAIMIPlugin`, `DetermineBasalAIMI2` | Le modèle UAM est la fonction pure `UamPureModel` sur toutes les plateformes ; il n'y a plus de fichier modèle ni de chemin « pas de modèle ». Avec un fichier lisible sur arm64, la valeur est la même au bit près. Elle change là où TensorFlow Lite ne répondait pas ou répondait autrement : téléphone dont le fichier manquait ou ne se lisait pas (0 avant, la valeur du modèle maintenant), émulateur x86_64 (autres bits). L'argument `uamModelPresent` du tick et le compteur `UAM_MODEL_MISSING` écrit par le tick sont retirés. Verrou : aucun des 62 scénarios ne change, les 62 jumeaux sans modèle sont retirés. Le cœur Rust ne doit pas porter de chemin « pas de modèle ». | C3 (tranche UAM), entrées du tick | non |
| 2026-12-10 | non commité (retrait du câblage TensorFlow Lite) | `uam`, `DetermineBasalAIMI2`, `AimiUamHandler` | Pas de changement de dose. L'argument `uamPredictor` du tick n'accepte plus null ; `AimiUamHandler.predictSmbUam` ne rend plus 0 pour « pas de prédicteur » (il rend encore 0 si le prédicteur échoue). `calculateSMBFromTflite` s'appelle `calculateSMBFromUamModel`. Verrou : les deux fichiers ne changent pas. Le cœur Rust reçoit toujours un modèle. | C3 (tranche UAM), entrées du tick | non |
| 2026-12-11 | 13e61c4a63 et sa fusion | `DetermineBasalAIMI2`, `safety` | Les SMB de la boucle ne comptent plus comme intention de repas : `MealSafetyContext.manualBolusAgeMin` ne lit plus que le dernier bolus manuel (type NORMAL), lu une fois par tick, une lecture ratée vaut « aucun ». Avant, chaque SMB coupait l'alerte d'hypo prédite (`PredictiveHypoEvaluator`) et ouvrait `PREDICTIVE_HYPO_MEAL_BYPASS` pendant 45 min. Le prébolus FCL (livré comme SMB) n'ouvre plus l'intention non plus. Verrou réécrit : 28 scénarios changent, seulement dans les textes (`MEAL_CONTEXT`, raison de la suppression, `chaos`), dans 5 courbes UAM et dans l'empreinte du journal de décision ; aucun SMB, débit ni préférence. | C2 (verrou de dose), entrées du tick | non |
| 2026-12-11 | 61872fe5af | `pkpd`, `effects`, `keys` | Nouvelle option d'essai `OApsAIMIPkpdFclMealMomentum` (désactivée par défaut) : pendant les 120 min après une note `fcl`, le momentum de la courbe hybride décroît de 0,97 par pas au lieu de 0,85. Lue seulement pendant un repas FCL. Verrou : rien ne change. | réglages (C2.2) | non |
| 2026-12-11 | e483b1495f, d4cedc9f4a, ba34afb106 | `safety`, `tpo`, `patient`, `smb`, `autodrive`, `risk` | Grossesse : quand le mode est appliqué, une ancienne valeur de 65 mg/dL ou plus n'est plus une hypo pour les gardes après-hypo (`PostHypoThreshold`) : classeur après-hypo (70), garde de rebond et palier repas (75), plafond de projection après-hypo (75), récupération et engagement Autodrive, mélange MPC/PI, sessions TPO (ligne 65, bas récent sous 80), charge d'hypo de la mémoire d'événements (rampes à ligne + 2, + 5, + 15). Les gardes qui agissent avant un bas ne changent pas. Sans mode grossesse, rien ne change. Verrou : rien ne change à cause de ce point (les scénarios de grossesse ne bougent que par le contexte repas de 13e61c4a63). | C2 (verrou de dose), réglages (C2.2) | non |

| 2026-12-18 | 3c0c175283 (constaté le 18/12/2026) | `learning`, banc de rejeu | `BasalMlTrainingCoordinator` prend un `ProfileFunction` et construit un second jeu d'étiquettes (« outcome ») à partir du profil. Le banc n'a jamais été mis à jour, donc tout le source set `androidHostTest` de `:plugins:aps` ne compilait plus et le verrou n'a pas été réécrit depuis `25878a9461`. Avec le `ProfileFunction` du banc qui répond `null`, la branche « outcome » ne tourne pas et le coordinateur garde son repli sur l'étiquette de réponse. Verrou réécrit : **16 lignes retirées**, toutes des écritures en double `fileWriteOfOtherThread[1]` de `/aimi/basal_ml_training_state.json`, identiques octet pour octet à la ligne `[0]` du même tick ; aucun champ de résultat, aucun texte. Ce qui produisait cette seconde écriture avant le commit n'a pas été établi. Mesuré, non appliqué : donner un profil au banc ne déplace **aucun** champ de dose ni aucun texte, mais ajoute 441 lignes d'`AIMI_Decisions.jsonl` (longueur et empreinte) et déplace les écritures d'état d'entraînement (16 en moins, 4 nouveaux ticks). Écarté pour l'instant : le `BasalNeuralLearner` du banc est le vrai et la clé de basale adaptative est active par défaut, donc un modèle publié pendant un rejeu doserait le tick suivant. | C2 (verrou de dose) | non |

| 2026-12-26 | 945bfd08c4 puis le commit « garde hyper » | `basal` (`BasalDecisionEngine`, `EngineHyperRateBound`), `core/keys` | Deux branches de plus passent par `EngineHyperRateBound`, sous la clé existante `OApsAIMIEngineHyperRateBound` (éteinte par défaut, donc ombre seule) : « repas au-delà de 30 min et en hausse » (`finalBasalRate × (delta × boost)`, sans limite) et « lune de miel, BG > 170 » (`finalBasalRate × facteur glycémie`). **Nouveau dans `evaluate` : une garde glycémique.** La borne ne s'applique qu'à partir de `MIN_BG_MGDL = 120` mg/dL ; en dessous le verdict est calculé et exporté (nouveau champ `in_hyper` au journal) mais jamais appliqué, et une glycémie non finie bloque la borne. Sans cette garde, la branche repas, qui n'a aucune garde glycémique propre, aurait coupé un débit en hausse à moins que la basale du profil dès 93 mg/dL, là où le facteur passe sous 1,0. Sur les 569 verdicts mesurés, la garde ne change rien : la glycémie la plus basse vue sur une branche armée est 120,2. La borne ne peut jamais relever un débit, elle rend `min(raw, bound)`. Branches écartées, chacune avec sa raison en commentaire : « forte hausse » (plafonnée à `profil × 2,0`, sous la borne à toute glycémie que la branche peut voir, donc la borne ne se déclencherait jamais) ; « repas, 30 premières minutes » (`× 10,0` gardé par décision de l'auteur, pour ne pas retarder le départ d'un repas) ; « eventual BG > 120 » (multiplie `basalEstimate`, une estimation TDD loin de `max_basal` ; mesurée sur 230 déclenchements, sortie 0,52–2,62 U/h, et la borne aurait mordu 230 fois sur 230 en remplaçant l'estimation personnalisée par la basale du profil) ; « dîner 30–90 min » (le facteur 0,5/0,8 **n'est pas un frein** : il s'applique à `finalBasalRate`, bâti avec la courbe `interpolate` bien plus raide, donc à 160 mg/dL la branche demande environ huit fois la basale profil et la borne la diviserait par deux — laissée seule faute de déclenchement mesuré, à mesurer avant d'y toucher). Verrou : les deux fichiers ne changent pas, aucune branche bornée ne tourne dans les 62 scénarios. | C2 (verrou de dose), réglages (C2.2) | non |
| 2026-12-27 | 15a83b0168 | `smb`, `DetermineBasalAIMI2`, `core/keys` | **Suppression** de `HyperFallbackCorrection` et de sa clé `OApsAIMIHyperFallbackCorrection`. Pas un changement de dose : le bloc était annoté « Observation only » et tournait après que la liaison soit terminale, donc la clé n'a jamais changé une dose, alors qu'elle était **allumée** sur le téléphone (1784 ticks sur 1785). Et la porte ne pouvait pas s'armer : `propose()` refuse sauf si l'état du producteur dit « pas d'entrée », or l'état passé est `AimiUamHandler.lastState`, `USABLE` sur les 1785 ticks, y compris les 61 où la glycémie dépassait 180 **et** la sortie du modèle valait zéro — le trou pour lequel l'objet avait été écrit. La chaîne `NO_INPUT` n'apparaît pas une fois dans 548 Mo de décisions. Retirés : l'objet, son test, le bloc du tick, l'export `hyper_fallback` et son champ, la clé, ses deux chaînes, le manifeste, l'écran, le schéma, deux lignes de trace. Verrou réécrit : **509 lignes, toutes des `fileWrite`** de `AIMI_Decisions.jsonl`, qui rétrécit de 114 octets ; vérifié par filtrage du diff que zéro ligne changée n'est autre chose. Le cœur Rust ne doit pas porter cette clé. | C2 (verrou de dose), réglages (C2.2) | non |
| 2026-12-27 | commit « garde post-hypo » | `safety` (`CorrectionAggressionGate`), `effects` (`ApplyLegacyMealModes`), `DetermineBasalAIMI2` | Trois réparations autour d'une hypo suivie d'un repas déclaré, **mesurées et non appliquées**, derrière la constante de code `CorrectionAggressionGate.POST_HYPO_MEAL_GUARD_APPLIED = false` — **pas une préférence**, par décision de l'auteur : une clé d'ombre survit à la question qu'elle mesure. (1) `hasHypoRecovery` est une note tapée par la personne et rien d'autre ; la suppression du prébolus lit maintenant aussi le minimum glycémique réel de la fenêtre de surveillance. (2) `isLowInsideDeclaredMeal` reçoit un test de temps : l'exemption ne vaut que si une hypo a eu lieu **depuis** la déclaration, le minimum étant pris sur une fenêtre bornée par l'âge de celle-ci. (3) `reboundCeilingMgdl` prend `max(cible effective, cible profil)` : une cible temporaire peut relever le plafond de rebond, plus l'abaisser. Chaque tick écrit `POST_HYPO_MEAL_GUARD[would|applied]` **seulement quand le verdict change**, avec la raison ; une cible temporaire qui déplace le plafond sans changer la décision reste muette. Verrou : `numbers.txt` inchangé, `texts.txt` change de **6 lignes**, toutes dans trois scénarios post-hypo (« low then rebound », « TPO, post-hypo session starts and runs out », « restart after a low changed the basal learner ») — aucun n'est un repas, donc le point (3) vaut au-delà des repas déclarés. | C2 (verrou de dose) | non |

### État des lieux après le rattrapage des autres branches (06/12/2026)

- La branche a été réécrite : les commits de C2.c et C2.d ont de nouveaux identifiants
  (le dernier est `15e528928a`), mais leur contenu est identique, fichier pour fichier.
- Environ 60 commits se sont ajoutés. Quatre touchent le chemin de dose (tableau
  ci-dessus). Les fichiers de référence du verrou ont été réécrits dans le commit de fusion
  `6ec364301e` : seuls deux scénarios de cycle bougent (`variable_sens`, `eventualBG`),
  aucun débit, bolus ni durée.
- Les garde-fous tiennent sur l'état actuel : verrou, rejeu exact depuis la capture seule,
  liste des lectures d'horloge. Les arguments de `determine_basal`, le format de capture, la
  base (version 38), l'espace de travail Rust et l'en-tête FFI n'ont pas changé.
- Écarts trouvés, en cours de correction : une lecture du fuseau du système dans le bloc du
  journal du rapport ; trois champs de `WCycleBelief` absents de la comparaison exacte de
  l'état ; le journal écrit depuis un autre fil dans le stockage du banc ; l'ovulation et
  l'échec d'écriture du CSV sans scénario.

## 14. Avancement

| Étape | État |
|---|---|
| C0.1 | fait (27/11) : crate `aimi-num`. `aimi-dose-core` sera créée en T1, quand elle aura du contenu. |
| C0.2 | fait : `aimi-num` et `aimi-ml-core` compilent pour `thumbv8m.main-none-eabi`, `thumbv8m.main-none-eabihf` et `thumbv7em-none-eabi`. Le choix `eabi` / `eabihf` se confirme en M0. |
| C0.3 | écrit, pas encore exécuté sur GitHub : `.github/workflows/rust-ci.yml`. |
| C0.4 | fait : arrondis, pas de pompe, bornes, conversions, fonctions `libm`. 32 tests. |
| C0.5 | fait : voir 14.1. |
| C0.6 | reporté au début de T1 : le schéma se définit sur les vraies structures, que C1 et C2 font apparaître. Le définir avant serait deviner. |
| C0.7 | fait (27/11) : voir 14.2. |

### 14.1 Résultat du test croisé des primitives (27/11/2026)

Le test Rust `kotlin_math_reference` génère une table de référence
(`RustMathReferenceFixture.kt`). Les tests Kotlin `RustMathReferenceTest` (toutes
plateformes) et `RustMathReferenceJvmTest` (JVM) comparent les bits.

| Règle | JVM (Mac) | Simulateur iOS |
|---|---|---|
| Les arrondis, `Round.roundTo` / `floorTo` / `ceilTo`, `sqrt`, `exp` sur Float | identique | identique |
| `exp` sur Double | identique | 13 écarts sur 117 |
| `ln` | identique | 5 sur 110 |
| `acos` | identique | 19 sur 106 |
| `pow` | identique | 8 sur 127 |

Deux écarts de règle sur `pow`, en plus du dernier bit : `1.0.pow(NaN)` vaut NaN sur la
JVM et 1.0 sur Kotlin/Native ; `10.0.pow(-5.0)` vaut `9.999999999999999E-6` sur la JVM
et `1.0E-5` sur Kotlin/Native. `aimi-num` suit la règle Java.

Conséquences :
- le chemin de dose ne donne pas les mêmes derniers bits sur iOS et sur Android
  aujourd'hui ;
- par la décision 1, sur iOS le chemin de dose doit appeler Rust pour `exp`, `ln`,
  `acos` et `pow` (étape C0.7 ci-dessous) ;
- la JVM testée est celle du Mac. Android a un autre moteur d'exécution : le même
  contrôle reste à faire sur un appareil Android.

Étape ajoutée — **C0.7** : façade mathématique du chemin de dose. Les quatre fonctions
sont exportées par la bibliothèque Rust ; sur iOS le chemin de dose les appelle.

### 14.2 C0.7 : façade mathématique (27/11/2026)

- Rust : `aimi-ml-ffi` exporte `aimi_num_exp`, `aimi_num_ln`, `aimi_num_pow`,
  `aimi_num_acos` (déclarées dans `aimi_ml.h`, sans changement de version d'ABI).
- Kotlin : `app.aaps.core.data.math.DoseMath` dans `:core:data`, avec les fonctions
  `exp`, `ln`, `acos` et `pow` du même paquet. Le code de dose les importe à la place de
  celles de `kotlin.math` ; les sites d'appel ne changent pas.
- Sur la JVM et sur Android, elles appellent `kotlin.math` : rien ne change.
- Sur iOS, `:plugins:ml` installe la bibliothèque Rust (`RustDoseMath`) à la création de
  `MlSmbAdjusterImpl`, donc avant le premier tour de boucle. Des derniers bits changent
  sur iOS pour s'aligner sur Android.
- Un build iOS fait sans Rust garde la bibliothèque mathématique d'iOS.

Périmètre converti : tout `openAPSAIMI`, `openAPSSMB` (`DetermineBasalSMB`,
`OpenAPSSMBPlugin`) et la courbe d'insuline `ICfg` de `:core:data`, donc l'IOB de tous
les algorithmes.

Pas converti, à traiter quand leur tour vient :
- `Round.kt` (`:core:interfaces`) : puissances de dix à exposant positif seulement dans
  l'usage courant, exactes sur les deux plateformes dans le test ;
- les lissages de glycémie (`:plugins:smoothing`) et `CalibrationMath` : ils produisent
  les glycémies d'entrée du tick ;
- `openAPSAutoISF`, `openAPSAMA`, `autotune`, `DexcomTirImpl`.

Règle pour la suite : le code de dose n'importe plus `kotlin.math.exp`, `ln`, `pow` ni
`acos`.

À faire plus tard : montrer sur l'écran d'état du plugin ML si la référence est
installée (`DoseMath.isInstalled`), et vérifier `kotlin.math` sur un appareil Android.
