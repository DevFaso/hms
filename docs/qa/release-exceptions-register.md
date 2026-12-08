# Registre des exceptions de mise en production (ligne G1)

> **Statut : PROPOSITION, non approuvée.** Aucune exception de ce registre n'est en vigueur tant que le propriétaire du projet ne l'a pas approuvée, signée et datée (§10 et §11).

- **Ligne du scorecard :** G1, « no release-blocking defect; exceptions have an approver, mitigation and expiry » (`docs/qa/go-live-scorecard.md`).
- **Mis à jour le :** 2026-12-08, sur `origin/develop` `e5f8f5fbe`, qui est aussi `main` `f0cf4d315` (synchronisation #20). Versions précédentes : 2026-12-06 (`7030631a7`), 2026-12-05, 2026-12-04. Cette version est reconstruite à partir des rapports r94 (2026-12-06) et r95 (2026-12-07, dev : backend `912caa888`, portail `ef691e1c4`), de `no-tested.md` et des PR fusionnées depuis le 2026-12-04.
- **Rondes de QA prises en compte :** r81 à r95. Les trois rapports r95 sont `dev-qa-run-2026-12-07-r95-retest-clinical.md`, `-money-admin.md` et `-patient-language.md`.
- **Règle de classement :**
  - **(A) à corriger ou à constater avant le premier hôpital** : le défaut donne une donnée clinique fausse, un montant faux, une fuite de confidentialité ou d'accès, ou empêche d'enregistrer ; ou son correctif n'a jamais été vu fonctionner.
  - **(R) correctif fusionné, re-test attendu** : se ferme sur un re-test réussi ; ne s'approuve pas, ne s'accepte pas.
  - **(B) acceptable comme exception** : un contournement existe et un utilisateur de l'hôpital peut le suivre.
- **Échéance maximale d'une exception :** 60 jours après le 2026-12-08, soit le **2027-02-06**. À l'échéance, l'exception est corrigée, renouvelée par écrit ou devient bloquante.
- **Défauts de sécurité :** une ligne neutre ici, le détail seulement dans la copie privée `C:\dev\hms-private`. Ce dépôt est public : aucun détail d'exploitation, aucun point d'accès avec sa charge, aucun nom, téléphone ou e-mail.

## À approuver (résumé du 2026-12-08)

**Ouverts, Medium et plus : 22** (Critical 0, High 3, Medium 19). **Lows : 373**, à approuver en bloc.

| Gravité | Nombre | Lesquels |
|---|---|---|
| Critical | **0** | Aucun, ni en QA ni dans la copie privée. |
| High | **3** | D6900 (régression, correctif fusionné le 2026-12-07, re-test attendu), S4-H2 (opération sur prod), S4-H3 (travail commencé) |
| Medium | **19** | (A) 5 : S4-M4, S4-M5, S4-M10, D6404, PM-1 ; (R) 9 : D6000, D6003, D6006, D6102, D6203, D6205, D6410, S4-M15, S4-M20 ; (B) 5 : D6005, D6105, D6201, D6307, D4701 |
| Low | **373** | 244 repris du 2026-12-06 sans re-comptage, plus 129 issus de r94 et r95 (§6) |

**Ce que le propriétaire signe (§10) :**

1. **Les cinq exceptions (B) du §4**, ligne par ligne : D6005, D6105, D6201, D6307, D4701. Chacune a sa gravité, son domaine, sa raison d'être acceptable, sa mitigation et son échéance (2027-02-06). Une ligne refusée devient bloquante.
2. **Le bloc des Lows** (§6, 373, échéance 2027-02-06). Les Lows ne bloquent pas (règle du propriétaire du 2026-11-02).
3. **La décision D5156** : nommer deux administrateurs de plateforme avant le lancement.
4. **Seulement si un point (A) n'est pas corrigé à temps** : son acceptation écrite, ligne par ligne (§10). Je ne la recommande pour aucun d'eux (voir ci-dessous).

**À corriger plutôt qu'à accepter (je ne recommande pas de les signer) :**

| Point | Gravité | Ce qui reste à faire | Qui |
|---|---|---|---|
| D6900 | High | Re-test sur dev du correctif #1572 (suppression d'un résultat de laboratoire non validé), puis fermer D6504 avec lui | Claude (ronde r96) |
| S4-H2 | High | Appliquer sur prod la procédure `docs/runbooks/key-rotation.md` (nouvelle clé active, ré-chiffrement jusqu'à COMPLETE), puis constater | Propriétaire présent, Claude guide |
| S4-H3 | High | Poursuivre le plan en 12 PR (PR 1 fusionnée, #1526) ; aucune donnée réelle de patient sur prod avant la PR 11, ou preuve écrite de l'hébergeur | Claude (PR) ; propriétaire (preuve de l'hébergeur) |
| S4-M4 | Medium | Réglage d'hébergement de la périphérie réseau, à corriger et à constater sur dev et prod (quelques minutes) | Propriétaire |
| S4-M5 | Medium | Correctif partiel fusionné (#1508) ; constater le réglage de prod des connexions internes | Propriétaire, Claude |
| S4-M10 | Medium | Correctif, ou décision écrite sur l'usage du second chemin de connexion en prod | Propriétaire décide, Claude corrige |
| D6404 | Medium | Test avec le propriétaire présent : un code SMS doit être lu sur son téléphone (jamais « non testable ») | Propriétaire présent |
| PM-1 | Medium | Fusionner #1580 (brouillon) ; trancher les champs restants (constantes, vaccinations, antécédents chirurgicaux) | Claude (PR) ; propriétaire (décision produit) |
| D6000, D6003, D6006, D6102, D6203, D6205, D6410 | Medium | Une ronde de re-test sur dev (mise en page et glossaire, #1534 et #1535, jamais re-testés) | Claude (r96) |
| S4-M15, S4-M20 | Medium | Re-vérification privée des correctifs fusionnés (#1508, #1509) ; ils se ferment alors, ils ne s'acceptent pas | Claude (copie privée) |

Ne pas oublier : **le verdict G1 reste FAIL tant que rien n'est signé et que les points (A) ne sont pas réglés.**

## 1. Synthèse

| Catégorie | Nombre | Détail |
|---|---|---|
| **Medium et plus ouverts** | **22** | 3 High, 19 Medium (voir « À approuver ») |
| dont **(A) à corriger ou à constater avant le premier hôpital** | **8** | D6900, S4-H2, S4-H3, S4-M4, S4-M5, S4-M10, D6404, PM-1 (§3.1) |
| dont **(R) correctif fusionné, re-test attendu** | **9** | D6000, D6003, D6006, D6102, D6203, D6205, D6410, S4-M15, S4-M20 (§3.2) |
| dont **(B) exceptions proposées** | **5** | D6005, D6105, D6201, D6307, D4701 (§4) |
| **Critical ouverts** | **0** | Aucun Critical n'est ouvert. |
| **High ouverts** | **3** | D6900, S4-H2, S4-H3. Les High de r94 (D6400, D6401, D6100, D6501, D6502) sont clos (r94, retest du 2026-12-06). |
| **Lows ouverts** | **373** | 267 sans correctif complet livré, 106 avec correctif fusionné et re-test en attente (§6) |
| **Clos depuis le 2026-12-04** | **83 Medium ou plus** | 47 jusqu'au 2026-12-06 (lignes du §7.1, D3220 inclus ; décompte à partir du registre du 2026-12-06) et 36 depuis, par r94 et r95 (§7.0) |

**Verdict G1 au 2026-12-08 : FAIL.** Huit points (A) restent ouverts, neuf correctifs attendent leur re-test, et aucune exception n'est approuvée.

## 2. Méthode et limites

- **Sources lues :** les rapports du 2026-12-05 (`dev-qa-run-2026-12-05-r84a.md`, `-r84b.md`, `-r85-d5041.md`, `-r86-clamav.md`, `-r87-d5204-k4m3.md`, `-r88-moov.md`) ; r81 à r83 ; `go-live-scorecard.md` ; `no-tested.md` (dette du 2026-12-05) ; le relevé privé `C:\dev\hms-private\qa\security-findings-status-2026-12-04.md` ; l'état des PR #1484 et #1485 (`gh pr view`, 2026-12-05) ; `git log origin/develop` (aucun commit ne cite D3220 depuis #1369).
- **Règle de statut :** un défaut n'est **clos** que si une ronde de QA l'a re-testé « FIXED », ou, pour un réglage de prod, si le propriétaire l'a constaté. Un correctif fusionné mais non re-testé est « correctif fusionné, re-test en attente ». Le dernier rapport qui cite un identifiant fait foi.
- **Réévaluations du 2026-12-05 (soir) :** réévaluation ASVS de S4 et re-vérification de K4 constat par constat, sur develop `739c6f42b`, gardées dans la copie privée (`security/asvs-reassessment-2026-12-05.md`, `security/k4-recheck-2026-12-05.md`). Elles ajoutent 7 constats Medium et plus, et 34 Lows, à ce registre.
- **Constats privés :** leur statut vient du relevé privé du 2026-12-04 (relecture du code contre develop, pas une ronde de QA), mis à jour ici par r84a (politique de sécurité du contenu), r86 (S4-M16), r87 (K4-M3) et l'état des PR #1484 et #1485.
- **S4-H6, prod :** le 2026-12-05, cette mise à jour a lu l'en-tête du portail de prod : la politique de sécurité du contenu y est appliquée (en-tête `content-security-policy`, plus « report-only »). Ce n'est pas une ronde de QA ; le contrôle complet (aucune violation de l'application) est celui de r84a sur dev.
- **Gravité :** celle du rapport qui a créé l'identifiant. Aucune gravité n'a été abaissée ici.
- **Collision d'identifiants :** la ronde r82 « balayage des routes » a utilisé D5000 à D5010, et r83 a réutilisé D5000 à D5002. Les premiers sont notés **« D5000 (r82) »**, les seconds **« D5000 (r83) »**.
- **Compte de r84a :** le verdict annonce 5 Lows (D5100–D5104), mais le tableau en liste 6 (D5105 en plus) et le décompte du corps dit 6. Ce registre compte les 6 listés.
- **D4702 :** r84a le dit « PARTLY ». La console de santé des intégrations est corrigée ; le même défaut subsiste dans le journal des messages, déposé comme **D5103 (Low)**. D4702 sort donc des Medium, et son reste est compté parmi les Lows (§6, L7).
- **D4712 :** fermé pour le cas « réception inconnue » (r88). Les états « reçu » et « échec » ne peuvent pas être observés : Ikoddi ne renvoie ni identifiant de message ni accusé de réception. C'est une limite du fournisseur, pas un défaut ouvert ; D5502 (Low) note l'absence de trace dans le journal.
- **`no-tested.md` :** son en-tête date du 2026-10-27, mais la dette du 2026-12-05 (D5300–D5304, D5400–D5402, D5500–D5502) y a été ajoutée.
- **Lows anciens (r70–r78) :** 52 Lows du registre du 2026-11-26 ne sont cités par aucun rapport depuis r78. Leur statut est repris tel quel (§6, L5). Aucun Low n'a été re-testé le 2026-12-05.
- **Mise à jour du 2026-12-08 :** sources ajoutées : r94 (cinq rapports par groupe, la synthèse, la vérification serveur et le retest des cinq High), les trois rapports r95, `gh pr list --state merged` (80 PR, 2026-12-04 à 2026-12-08), `git merge-base` pour savoir ce qui est sur `main`. Les identifiants D6xxx viennent des rapports r94 ; la gravité est celle du rapport qui a créé l'identifiant, sauf D6100 (relevé de Medium à High, puis clos) et D6004, D6208 (reclassés Low par la vérification serveur).
- **« 13 non corrigés en r95 » :** ce sont surtout des Lows reportés par #1561 (D6110, D6129, D6130, D6209, D6214, D6229, D6230, D6232, D6235, D6330, D6339, D6433, D6439) ; D6339 est un Low. Aucun n'est ici un Medium. La seule régression de r95 est D6900 (High), corrigée par #1572.
- **Les points (R) ne sont pas des exceptions :** ils se ferment sur un re-test réussi (règle de statut ci-dessus). Si le re-test échoue, la ligne passe en (A).
- **PM-1 :** ligne propre à ce registre (pas un identifiant de QA), pour regrouper #1577, #1579 et #1580 et la décision sur les champs restants.
- **Étendue de la mise à jour :** la liste (R) ne contient que les Medium de r94 que ni r95 ni le retest r94 ne citent ; si l'un d'eux a été vu par un autre rapport, il se ferme ici dès que ce rapport est lu.


## 3. (A) et (R) : à corriger ou à constater avant le premier hôpital

### 3.1 (A) Ouverts : non acceptables en l'état

| ID | Gravité | Domaine | Description | Où en est la correction | Ce qui lève le blocage |
|---|---|---|---|---|---|
| **D6900** (avec D6504) | **High** | Laboratoire, suppression d'un résultat non validé | Régression introduite par #1565 : la suppression d'un résultat saisi par erreur répondait par une erreur serveur et ne supprimait rien ; le laboratoire ne pouvait plus retirer un résultat. | **Correctif fusionné le 2026-12-07 (#1572, sur prod par la synchronisation #20)** : la méthode redevient transactionnelle, et une garde sur toute la classe (méthodes qui prennent un verrou sans transaction) a été ajoutée. Pas de re-test sur dev. | Re-test sur dev : suppression d'un résultat non validé, la demande revient à son état précédent ; D6504 se ferme avec. |
| **S4-H2** | High (sécurité) | Gestion des clés de chiffrement | Constat privé. Détail : `C:\dev\hms-private\security\asvs-reassessment-2026-12-05.md`. | Correctif fusionné (#1510) et écran de super-administrateur (#1525) ; l'écran a été vu sur dev en r95 (analyse en lecture seule, D6313 et D6314 corrigés ; le ré-chiffrement n'a pas été lancé). **L'opération sur prod n'est pas constatée** dans les sources lues. | Procédure `docs/runbooks/key-rotation.md` appliquée sur prod et constatée ; ou acceptation écrite avec un approbateur nommé (§10). |
| **S4-H3** | High (sécurité) | Protection des données au repos | Constat privé. Même référence. | **En cours** : plan en 12 PR ; PR 1 fusionnée (#1526, base des clés d'index et du convertisseur, interrupteur éteint par défaut, aucune colonne chiffrée). Condition : aucune donnée réelle de patient sur prod avant la PR 11. Les textes cliniques libres ne sont pas couverts par ce plan. | Correctif, ou preuve écrite de l'hébergeur (volumes **et** sauvegardes chiffrés) acceptée par un approbateur nommé (§10). |
| **S4-M4** | Medium (sécurité) | Configuration de la périphérie réseau | Constat privé. Même référence. | Réglage d'hébergement, aucune PR ; à vérifier aussi sur prod. | Réglage corrigé et constaté ; ou acceptation écrite (§10). |
| **S4-M5** | Medium (sécurité) | Connexions internes | Constat privé. Même référence. | **Correctif partiel fusionné (#1508)** : connexion de la base et courrier configurés pour exiger le chiffrement quand l'hébergement le permet. Reste à constater le réglage de prod ; les autres services internes ne sont pas couverts par cette PR. | Constat écrit du réglage de prod ; ou acceptation écrite (§10). |
| **S4-M10** | Medium (sécurité) | Authentification, second chemin de connexion | Constat privé. Même référence. | Aucune PR depuis le 2026-12-05. | Correctif, ou décision écrite sur l'usage de ce chemin en prod (§10). |
| **D6404** | Medium (accès, mineurs) | Portail patient, adolescent de 15 ans | Un adolescent de 15 ans ne doit pas pouvoir retirer seul l'accès d'un parent vérifié à l'accueil. | #1563 fusionnée ; l'API et l'affichage sont cohérents, le refus serveur est couvert par les tests unitaires, mais le cas « parent vérifié » n'a **jamais été exercé** sur dev : il demande un code SMS lu sur le téléphone autorisé du propriétaire (r94, r95). | Test avec le propriétaire présent (« nécessite le propriétaire », pas « non testable »). |
| **PM-1** | Medium (confidentialité) | Lectures du patient (résultats de laboratoire, visites, résumés de visite) | Ligne du registre, pas un identifiant de QA. Règle du propriétaire : le patient et ses mandataires ne reçoivent que ce que l'écran du patient lit ; la note interne du laboratoire et le nom du technicien n'en font pas partie. | **#1577 et #1579 fusionnées le 2026-12-08** (résultats ; visites). **#1580 est un brouillon ouvert** (résumés de visite). Restent hors PR, en attente d'une décision produit : constantes, vaccinations, antécédents chirurgicaux (notes et noms du personnel). | #1580 fusionnée et re-testée ; décision sur les champs restants. |

### 3.2 (R) Correctif fusionné, re-test attendu : à fermer, pas à accepter

Ces défauts sont des Medium de r94. Leur correctif est fusionné (#1534 pour la mise en page, #1535 pour le glossaire), mais **aucun rapport r95 ne les cite**. Selon la règle de statut (§2), ils restent ouverts jusqu'à un re-test.

| ID | Gravité | Domaine | Constat de r94 | Correctif | Ce qui ferme |
|---|---|---|---|---|---|
| D6000 | Medium | Tableau de bord du médecin | Colonne à 0 px, texte vertical dans « Résultats à examiner » | #1534 (mise en page) | Re-test à 1440 et 768 px |
| D6003 | Medium | Réglages, tous rôles | Mots coupés dans /settings | #1534 | Re-test |
| D6006 | Medium | Vocabulaire clinique | Consultation / Visite / Séjour ; deux boutons « Nouvelle consultation » | #1535 (glossaire arrêté) | Re-test |
| D6102 | Medium | Demande de sang, laboratoire | Fenêtre sans style | #1534 | Re-test |
| D6203 | Medium | Facturation | Panneau de facture compressé à 1440 px | #1534 | Re-test |
| D6205 | Medium | Pharmacie, facturation | « Demandes de remboursement » : deux sens opposés | #1535 (glossaire) ; non vérifié | Re-test |
| D6410 | Medium | Vue du mandataire | Tableaux sans style | #1534 | Re-test à 1440 et 390 px |
| S4-M15 | Medium (constat privé) | Documentation de sécurité | Constat privé (réévaluation de S4 du 2026-12-05) | #1508 : modèle de menaces et politique des clés publiés (`docs/security/threat-model.md`, `docs/security/key-management.md`) | Re-vérification privée |
| S4-M20 | Medium (constat privé) | Intégrations entrantes | Constat privé | #1509 fusionnée (webhook entrant des pharmacies partenaires) | Re-vérification privée |

D6004 et D6208 (Medium en r94) sont reclassés Low : la vérification serveur de r94 (`dev-qa-run-2026-12-06-r94-func-authz.md`) a montré que le serveur respecte déjà la règle ; seul un libellé ou un champ d'écran reste (§6, L10).

## 4. (B) Exceptions proposées, Medium et plus

Statut de chaque ligne : **proposée, en attente d'approbation**. Les colonnes « Approbateur (nom) » et « Date d'approbation » sont à remplir par le propriétaire. Approbateur proposé pour toutes les lignes : **Propriétaire du projet**. Échéance proposée : **2027-02-06**.

| ID | Gravité | Domaine | Description | Pourquoi c'est acceptable pour un premier hôpital | Mitigation (ce que fait l'utilisateur de l'hôpital) | Échéance | Approbateur (nom) | Signature | Date |
|---|---|---|---|---|---|---|---|---|---|
| D6005 | Medium | Notifications cliniques, toutes | Les rappels d'alerte gardent le texte d'origine : la date de la mesure manque sur les anciennes alertes (créées avant le déploiement), et les alertes ne sont pas regroupées ni liées au dossier. Les durées sont déjà lisibles (« 7 j 8 h »). Une alerte neuve n'a pas pu être créée en r95 (escalade réelle). | L'alerte est bien émise et reste à acquitter ; seule la date de la mesure manque sur les anciennes. Un hôpital neuf n'a pas d'anciennes alertes. Aucun montant ni aucune donnée clinique n'est faux. | L'infirmier lit la date de la mesure dans l'onglet Signes vitaux du dossier. Vérifier l'affichage de la date sur la première alerte réelle ou de test. | 2027-02-06 | | | |
| D6105 | Medium | Laboratoire, tableau de bord | Le tableau de bord du biologiste et les listes ne disent pas toujours le même nombre (« 2 en attente » contre 3 dans la file de validation) ; le panneau « File de travail labo » reste générique. | Les listes (`/lab` et la file de validation) font foi et sont justes ; seul le compteur du tableau de bord diverge. Aucun résultat ni aucune validation n'est faux. | Le biologiste travaille depuis la liste, pas depuis le chiffre du tableau de bord. | 2027-02-06 | | | |
| D6201 | Medium | Accueil, file d'attente et suivi des patients | Les venues anciennes non clôturées restent affichées (bandeau et date « Du … » ajoutés) ; la colonne « Parti sans être vu » et des attentes de plusieurs centaines d'heures subsistent. | Le correctif réduit la confusion (bandeau, date) ; les venues anciennes viennent surtout des données de test de dev. Aucun montant ni donnée clinique n'est faux. | La réception clôture les venues non terminées des jours précédents ; elle lit le bandeau. | 2027-02-06 | | | |
| D6307 | Medium | Plateforme, analytique du super-administrateur | La tendance des rendez-vous n'a ni valeurs ni échelle, couvre 14 jours sur 30 et n'a pas de sélecteur de période ; les indicateurs demandent « Choisissez un hôpital » sans dire où. | Page de pilotage de la plateforme, sans effet sur les soins ni sur l'argent. Les trois indicateurs disent désormais qu'ils ne se calculent pas sans hôpital. | Le super-administrateur choisit l'hôpital ; l'administrateur d'hôpital lit son propre tableau de bord, qui est cohérent. | 2027-02-06 | | | |
| D4701 | Medium | Plateforme, boîte du super-administrateur | La demande d'un prestataire n'arrive pas dans la boîte du super-administrateur. | #1420 fusionnée ; non testable en r84a (aucun compte d'administrateur de prestataire sur dev) et jamais re-testé depuis. Sans prestataire inscrit, il n'y a pas de demande à perdre au premier jour. | Le super-administrateur ouvre chaque jour la liste des prestataires « En attente de vérification ». | 2027-02-06 | | | |

## 5. Constats de sécurité de la copie privée

Statut au 2026-12-08 (les lignes S4-H2, S4-H3, S4-M5, S4-M15 et S4-M20 sont mises à jour ; les autres sont inchangées depuis le 2026-12-05). Sources : `C:\dev\hms-private\qa\security-findings-status-2026-12-04.md`, r84a, r86, r87, l'état des PR, puis la réévaluation de S4 et la re-vérification de K4 du 2026-12-05 (copie privée). Aucun détail ici.

| Identifiant | Gravité d'origine | Statut | Preuve | Classement |
|---|---|---|---|---|
| K4-H1 | High | Clos, résidu Low | Relevé privé du 2026-12-04 | Résidu au §6 (L8) |
| K4-H2 | High | Clos | Relevé privé du 2026-12-04 | — |
| K4-H3 | High | Clos | Relevé privé du 2026-12-04 | — |
| K4-M1 | Medium | **Clos (A)** (#1485), re-testé FIXED en r92 | Re-vérification privée de K4 du 2026-12-05 ; r92 | — |
| K4-M2 | Medium | Clos | Relevé privé du 2026-12-04 | — |
| K4-M3 | Medium | **Fermé sur dev** (r87, #1488, sur prod depuis la synchronisation #15) | `dev-qa-run-2026-12-05-r87-d5204-k4m3.md` | Plus de défaut ; politique retenue provisoirement par règles générales, « provisoire — à revoir à la mise en service avec l'établissement » (§10). Le contenu réel du SMS n'a été vu qu'à la lecture du code (il faut le propriétaire et un téléphone autorisé). |
| K4-M4 | Medium | Clos, résidu Low | Relevé privé du 2026-12-04 | Résidu au §6 (L8) |
| S4-H6 | High | **Clos** | r84a (politique appliquée sur dev, aucune violation de l'application) ; en-tête appliqué lu sur prod le 2026-12-05 | Le blocage de l'analytique de Cloudflare est D5100 (Low) |
| S4-M7 | Medium | Réduit à un résidu Low | Relevé privé du 2026-12-04 (prod tourne sur une seule instance) | Résidu au §6 (L8) |
| S4-M14 | Medium | **Clos (A), fusionné le 2026-12-05** (#1484), résidu Low | Réévaluation privée de S4 du 2026-12-05 | Résidu au §6 (L9) |
| S4-M16 | Medium | **Clos sur dev et prod** | r86 (`dev-qa-run-2026-12-05-r86-clamav.md`) ; santé `clamav` UP sur prod constatée par le propriétaire le 2026-12-05 | — |
| S4-M17 | Medium | Clos, résidu Low | Relevé privé du 2026-12-04 | Résidu au §6 (L8) |
| S4-M18 | Medium | Clos | Relevé privé du 2026-12-04 | — |
| S4-H2 | High | **Correctif fusionné (#1510, #1525), opération sur prod en attente** | Réévaluation privée de S4 du 2026-12-05 ; #1510 ; r95 (écran vu sur dev) | **(A)** (§3.1) |
| S4-H3 | High | **Ouvert, travail commencé** (PR 1 sur 12 fusionnée, #1526) | Même source ; #1526 | **(A)** (§3.1) |
| S4-M4 | Medium | **Ouvert** | Même source (contrôle en direct sur dev) | **(A)** (§3.1) |
| S4-M5 | Medium | **Ouvert, correctif partiel fusionné (#1508)** | Même source ; #1508 | **(A)** (§3.1) |
| S4-M10 | Medium | **Ouvert** (en partie corrigé) | Même source | **(A)** (§3.1) |
| S4-M15 | Medium | **Correctif fusionné (#1508), re-vérification privée attendue** | Même source ; #1508 | **(R)** (§3.2) |
| S4-M20 | Medium | **Correctif fusionné (#1509), re-vérification privée attendue** | Même source ; #1509 | **(R)** (§3.2) |

**Ligne S4 du scorecard :** réévaluée par écrit le 2026-12-05, verdict **FAIL** (26 exigences L2 en échec, contre 42 le 2026-11-23). Les autres constats de la réévaluation qui sont clos (dont les anciens High H1, H4, H5) ne figurent pas ici. **Ligne K4 :** re-vérifiée le 2026-12-05, 0 Medium ou plus ouvert ; reste le re-test sur dev de K4-M1.

## 6. Lows ouverts : tableau de synthèse

Les Lows ne bloquent pas (règle du propriétaire du 2026-11-02). Ils sont proposés **en bloc** comme une seule exception : une approbation, une échéance (2027-02-06). Un Low qui se révèle plus grave à l'usage passe au §3 ou au §4.

- **Approbateur proposé :** propriétaire du projet. **Échéance proposée :** 2027-02-06. Le compte de 244 vient du registre du 2026-12-06, non recompté ; les 129 de L10 et L11 sont comptés à partir des rapports r94 et r95. Un Low corrigé par une PR fusionnée depuis le 2026-12-06 peut encore figurer dans les 244 : le total est un maximum.
- **Mitigation commune :** ce sont des défauts d'affichage, de libellé ou de confort. Le serveur refuse ce qu'il doit refuser, et aucun montant ni aucune donnée clinique n'est faux. Les contournements notés au registre du 2026-11-26 (§4) restent valables pour les lignes L5.

| Réf. | Groupe | Identifiants | Nombre | État |
|---|---|---|---|---|
| L1 | Nouveaux en r83 | D5000 (r83), D5001 (r83), D5002 (r83), D5021, D5022, D5023, D5024, D5042, D5043, D5044, D5045, D5046, D5047, D5048 | 14 | Ouverts, pas de correctif. D5047 est l'exception déclarée par la correction de D4228 ; D5001 (r83) ne se voit qu'avec une horloge de poste décalée. |
| L2 | Nouveaux en r82 | Clinique D4903–D4909 (#1417) ; laboratoire et imagerie D4952–D4957 (#1416) ; facturation D4852–D4857 (#1421) ; pharmacie D4750–D4752, D4754–D4758 (#1413) ; plateforme D4705–D4710 (#1409, #1420) ; balayage des routes D5006 (r82) à D5010 (r82) (#1415) ; sécurité D4801, D4804, D4807, D4808 (#1412) ; liste nationale D5151, D5153, D5154, D5155 (#1419) | 46 | Correctif fusionné, re-test en attente |
| L3 | Lows r81 encore ouverts en r82, corrigés depuis | D4227, D4230–D4237 (#1421) ; D4109 (retrait de ligne), D4112, D4114 (#1417) ; D4159, D4160, D4161, D4163, D4167, D4170 (#1416) ; D4195, D4196, D4198, D4199 (#1413) ; D4274, D4277, D4278, D4281, D4282, D4283, D4284 (#1412) ; D4079, D4083, D4084, D4086, D4087, D4311, D4315, D4316, D4318, D4319 (#1420) ; D3949 (#1407) | 40 | Correctif fusionné, re-test en attente. D4079 et D4282 sont des défauts de sécurité (détail dans la copie privée). |
| L4 | Vus NON CORRIGÉS en r81 ou r82, sans correctif trouvé | D3311 (sage-femme libellée « MÉDECIN »), D3312 (action principale de la carte d'accouchement), D3313 (« provisoire » absent de trois alertes), D2589 (puce « Maternel » en double), D3212 (téléphone non groupé sur l'ordonnance), reste de D3861 (message de l'envoi SMS sans pharmacie), reste de D3866 (panneau du tableau de bord à 1 440 et 768 px), D4322 (réponses d'éligibilité en anglais, non re-testé), D4022 (espagnol, reclassé Low par la décision du 2026-11-25), acompte supérieur à la part du patient accepté sans avertissement (lacune r77), pas de `/reports` pour le comptable (lacune r77, en partie close) | 11 | Ouverts, pas de PR |
| L5 | Lows du registre du 2026-11-26 non revus depuis r78 | D4060, D3151, D2558, D3309, D3355, D3554 (sans doute couvert par le registre des incidents, D4102 vu FIXED en r82), D2313, D2615, D2650, D2652, D3001, D3555, D3405, D3407, D3413, D3414, D2314, D2680 (voisin de D4198), D2682, D2930, D2251, D2525, D3459, D2160, D4024, D3850, D3851, D3852, D3800, D3801, D3802, D3751, D3752, D3454, D3452, D3453, D3456, D3457, D3458, D3501, D3214, D2769, D2770, D2795, D2344, D4061, D4062 (r79), R72-UI, R73-IMPR, R74-390, R75-UI, NT-STAFF | 52 | Statut du 2026-11-26 repris sans re-vérification. D3751 est à revoir maintenant que la politique de sécurité du contenu est appliquée. |
| L6 | Lows corrigés avant r81, jamais re-testés | D3651, D3703, D3704, D3353, D3354, D3207, D3210, D3211, D3504, D3507, D3455, D2311, D2616, D2621, D2622, D2647, D2653, D3150, D3155, D4023 (#1398) | 20 | Correctif fusionné, re-test en attente |
| L7 | Nouveaux le 2026-12-05 et le 2026-12-06 | r84a : D5100 (analytique de Cloudflare bloquée par la politique), D5101, D5102, D5103 (reste de D4702), D5104, D5105 ; r84b : D5200, D5201, D5202, D5203, D5205 ; r85 : D5300–D5304 ; r87 : D5400–D5402 ; r88 : D5500–D5502 ; revue de #1505 (2026-12-06) : bouton « Annuler » visible au-dessus du seuil pour un approbateur non administrateur (le serveur refuse) | 23 | Ouverts, pas de correctif. Inscrits comme dette dans `no-tested.md`. D5100 est à régler avant de lire l'analytique de Cloudflare sur prod. |
| L8 | Résidus Low des constats privés | K4-H1 (résidu), K4-M4 (résidu), S4-M7 (résidu), S4-M17 (résidu) | 4 | Ouverts ; détail dans le relevé privé du 2026-12-04 |
| L9 | Lows des réévaluations privées du 2026-12-05 | S4 : 25 Lows de l'évaluation du 2026-11-23 encore ouverts, et 3 résidus Low (S4-M3, S4-M6, S4-M14) ; K4 : 6 Lows (K4-L1 résidu, K4-L4, K4-L5, K4-L7, K4-L8, K4-L9) | 34 | Ouverts ; détail dans la copie privée (`security/asvs-reassessment-2026-12-05.md`, `security/k4-recheck-2026-12-05.md`) |
| L10 | Lows de r94 encore ouverts après r95 | 15 NON CORRIGÉS (D6044, D6106, D6110, D6129, D6130, D6209, D6214, D6229, D6230, D6232, D6235, D6330, D6339, D6433, D6439) ; 27 PARTIELS (D6035, D6041, D6043, D6049, D6109, D6111, D6113, D6117, D6119, D6125, D6215, D6217, D6224, D6226, D6234, D6327, D6328, D6329, D6334, D6338, D6420, D6424, D6430, D6435, D6436, D6437, D6438); 61 non cités par r95 ; D6004 et D6208 reclassés Low | 105 | Ouverts. Sources : r95 (§2 de chaque rapport) et r94 (rapports par groupe). Les parties « réservées » ou « déclarées » par #1561 et #1566 sont une dette connue, pas une régression. |
| L11 | Nouveaux en r94 (retest) et r95 | D6600 ; D6700–D6706 ; D6800–D6807 ; D6901–D6908 | 24 | Ouverts, pas de correctif. D6902 (page d'urgence du super-administrateur : retour visuel avant le clic) est à regarder avant la première démonstration. |
| **Total** | | | **373** | 267 sans correctif complet livré (L1, L4, L5, L7, L8, L9, L10, L11) ; 106 avec correctif fusionné et re-test en attente (L2, L3, L6) |

## 7. Clos (re-testés FIXED sur dev, ou constatés par le propriétaire)

Pour mémoire ; ces lignes sortent du registre.

### 7.0 Clos depuis le 2026-12-06 (r94 et r95), 36 Medium ou plus

| IDs | Gravité | Preuve |
|---|---|---|
| D6400, D6401, D6402 | High, High, Medium | r94, retest du 2026-12-06 (`dev-qa-run-2026-12-06-r94-retest.md`), #1531 |
| D6100 | High | r94 retest ; #1530 |
| D6501 | High | r94 retest ; #1536 |
| D6502, D6403 | High, Medium | r94 retest ; #1533 ; D6403 re-vu en r95 (#1563) |
| D6503, D6405, D6406, D6407, D6408 | Medium | r95 (patient-language), #1563 |
| D6001, D6002, D6101, D6008 | Medium | r95 (clinique), #1566 et #1567 |
| D6007 | Medium | r95 (clinique), #1565 |
| D6103, D6104 | Medium | r95 (clinique), #1565 |
| D6200, D6204, D6206, D6207, D6311 | Medium | r95 (money-admin), #1564 |
| D6202, D6302, D6303, D6304, D6305, D6310, D6312 | Medium | r95 (money-admin), #1566 |
| D6300, D6301, D6306, D6308, D6309 | Medium | r95 (money-admin), #1565 |

Ces 36 lignes font 5 High (D6400, D6401, D6100, D6501, D6502) et 31 Medium ; aucun Critical. Les clôtures du 2026-12-05 restent au §7.1.

### 7.1 Clos le 2026-12-05

| ID | Gravité | Classe au 2026-12-04 | Preuve |
|---|---|---|---|
| D5020 | Medium (accès) | (A) | r84b (`dev-qa-run-2026-12-05-r84b.md`), #1481, sur prod depuis la synchronisation #15 |
| D5204 | **High** (accès, ouvert en r84b) | — | r87 (`dev-qa-run-2026-12-05-r87-d5204-k4m3.md`), #1487 |
| D5041, D5040 | Medium (argent) | (A) | r85 (`dev-qa-run-2026-12-05-r85-d5041.md`), #1482 |
| D4268 | Medium (sécurité) | (A) | Décision du propriétaire du 2026-12-05 (§10) et défi vérifié sur prod par le propriétaire ; sur dev, r87 montre le second facteur demandé aux administrateurs quel que soit le rôle choisi |
| D4950, D5002 (r82), D5003 (r82), D5004 (r82) | Medium | (A) | r84a (`dev-qa-run-2026-12-05-r84a.md`) |
| D4802 | Medium (sécurité) | (A) | r84a (dev) ; prod : vérifié sur prod par Claude le 2026-12-05, sonde /api/auth/login : 423 après 5 essais, 429 vers la 23e requête. Réglages autorisés par le propriétaire (détail dans le fichier privé) |
| D4800 | Medium (sécurité) | (B) | r84a (dev) ; prod : réglages autorisés par le propriétaire, vérifié sur prod par Claude le 2026-12-05, sonde /api/auth/login : 423 après 5 essais, 429 vers la 23e requête (détail dans le fichier privé) |
| D4711 | **High** | (B) | r88 (`dev-qa-run-2026-12-05-r88-moov.md`) : SMS d'activation reçu sur le téléphone Moov consenti du propriétaire |
| D4712 | Medium | (B) | r88, cas « réception inconnue » (voir §2) |
| D4901, D4146, D4850, D4851, D2681, D4700, D4703, D4704, D4304, D5150, D5152, D5156, D5000 (r82), D5001 (r82), D5005 (r82), D4803, D4806, D3451, D2401 | Medium | (B) | r84a. D5156 : le circuit est corrigé ; la décision sur les deux administrateurs de plateforme reste au §10. |
| D4702 | Medium | (B) | r84a « PARTLY » : console de santé corrigée ; le reste est D5103 (Low, §6 L7) |
| S4-M14 | Medium (constat privé) | (A) | #1484 fusionnée le 2026-12-05 (`739c6f42b`) ; réévaluation privée de S4 du 2026-12-05 ; résidu Low (§6, L9) |
| K4-M1 | Medium (constat privé) | (A) | #1485 fusionnée le 2026-12-05 (`b03829b2f`) ; re-vérification privée de K4 du 2026-12-05 ; re-test sur dev en attente (ligne K4 du scorecard) |
| S4-M16 | Medium (constat privé) | (A) | r86 (`dev-qa-run-2026-12-05-r86-clamav.md`) ; prod : santé `clamav` UP constatée par le propriétaire |
| K4-M3 | Medium (constat privé) | (A) | r87 ; confirmation juridique en attente (§10) |
| S4-H6 | High (constat privé) | (A) | r84a ; en-tête appliqué lu sur prod (§2) |
| K4-H1–H3, K4-M2, K4-M4, S4-M17, S4-M18, S4-M7 | High / Medium (constats privés) | (A) | Relevé privé du 2026-12-04 ; résidus Low au §6 (L8) |

Hors registre, également re-testé le 2026-12-05 : #1478 (renvoi de l'activation par SMS) PASS en r84b.

**Journal de S4-M16 :** dev fermé le 2026-12-05 (#1486, `5cbab9674` ; service privé `clamav` ; r86 : PDF propre accepté, fichier de test EICAR refusé sans rien enregistrer, audit `SECURITY_ALERT_TRIGGERED`, santé UP). Prod : synchronisation #15 (main `f40d5bc96` = develop `7f805933d`, retour arrière `d5316b7f8`) ; service privé `clamav-prod` ; le propriétaire a constaté la santé `clamav` UP. Retour arrière possible : retirer le réglage de l'hôte d'analyse et redéployer.

### 7.2 Clos avant le 2026-12-05

- **Medium et plus du registre du 2026-11-26 :** D2262, D2310, D2319, D2679 (r81) ; D3862, D3865, D3943, D3980, D3981, D3982, D4021 (r81) ; D3983 (r82) ; D4022 reclassé Low (décision du 2026-11-25). D3220 est clos sauf la carte d'accouchement (§4).
- **Ouverts en r81, FIXED en r82 :** clinique D4100–D4105 ; laboratoire D4140, D4141, D4142, D4143, D4144, D4147, D4148, D4149, D4150, D4151, D4153, D4176, D4177, D4178 ; pharmacie D4180–D4186 ; facturation D4220–D4224, D4226 ; plateforme D4300–D4303, D4305–D4310, D4312, D4317 ; sécurité D4260, D4261, D4262, D4264–D4267, D4269–D4272.
- **Ouverts en r82, FIXED en r83 :** D4753 (High), D4900, D4902, D4951, D4145, D4805 ; D4152 sur les listes de résultats critiques ; D4910 et D4228 (Lows).

## 8. Dette permanente de `tasklist.md`

Non recomptée pour cette mise à jour. Au 2026-11-26 : 79 sections « Standing debt » par PR, 461 entrées ouvertes, proposées comme exceptions de classe ; et deux sections non triées (« Standing platform debt », environ 390 entrées ; « Operational, open right now »). Les PR fusionnées depuis ont ajouté des sections. Le tri de ces sections par le propriétaire reste à faire avant que G1 puisse s'y appuyer.

## 9. Ce qui bloque encore G1

1. **Huit points (A)** : D6900 (re-test), S4-H2 (opération sur prod), S4-H3 (travail en cours), S4-M4, S4-M5, S4-M10, D6404 (test avec le propriétaire), PM-1 (#1580 et décision produit). Correctif et constat, ou acceptation écrite avec un approbateur nommé.
2. **Neuf points (R)** : une ronde de re-test (r96) sur dev pour D6000, D6003, D6006, D6102, D6203, D6205, D6410 ; une re-vérification privée de S4-M15 et S4-M20.
3. **Approbations** : les cinq lignes (B) du §4 (D6005, D6105, D6201, D6307, D4701) et le bloc des Lows du §6.
4. **Signatures et décisions** du §10 : D5156 (deux administrateurs de plateforme).
5. Ensuite : la ligne G1 du scorecard, avec le commit de la version et le lien vers ce registre signé.

Ne bloquent pas G1 : le verdict FAIL de la ligne S4 (hors jour un), au-delà de ses points (A) et (R) inscrits ici, et le tri de `tasklist.md` (§8), à condition que le propriétaire les accepte comme dette.

## 10. Approbation

| Portée | Décision | Approbateur (nom) | Date |
|---|---|---|---|
| §4, exceptions (B), ligne par ligne (D6005, D6105, D6201, D6307, D4701) | en attente | | |
| §6, Lows en bloc (373, échéance 2027-02-06) | en attente | | |
| D6900, S4-H2, S4-H3, S4-M4, S4-M5, S4-M10, D6404, PM-1, seulement s'ils ne sont pas réglés à temps : acceptation comme risque résiduel, ligne par ligne (non recommandée) | en attente | | |
| S4-M14 et K4-M1 | **sans objet** — fusionnés et clos (A) le 2026-12-05 | — | 2026-12-05 |
| K4-M3, règles d'envoi par SMS aux pharmacies partenaires (consentement d'abord, jamais de médicament sensible, SMS = référence et médicament seulement) | **retenu provisoirement (règles générales)** — provisoire — à revoir à la mise en service avec l'établissement ; plus de confirmation de juriste attendue | Propriétaire (décision du 05/12/2026) | 2026-12-05 |
| D5156, deux administrateurs de plateforme nommés avant le lancement | en attente | | |
| D4268, second facteur du super-administrateur | **fermé** — obligatoire pour super-admin et admin d'hôpital (décision du propriétaire) ; prod : liste par défaut du code (plus large), défi vérifié par le propriétaire ; dev : réglé sur ces deux rôles, propriétaire enrôlé | Propriétaire | 2026-12-05 |

## 11. Prêt pour approbation (2026-12-08)

État au 2026-12-08, develop `e5f8f5fbe`, prod `f0cf4d315` (synchronisation #20).

- **Ouverts, Medium et plus : 22.** Critical **0**, High **3** (D6900, S4-H2, S4-H3), Medium **19**.
- **Classe (A) : 8**, à régler avant la signature. **Classe (R) : 9**, à fermer par re-test. **Classe (B) : 5**, à approuver. **Lows : 373**, à approuver en bloc.
- **À décider à part :** D5156 (deux administrateurs de plateforme).

Le registre peut être approuvé et daté dès que les huit points (A) sont clos ou acceptés par écrit et que les neuf points (R) sont re-testés.

| | |
|---|---|
| Propriétaire du projet (nom) | |
| Décision (approuvé / refusé / approuvé avec réserves) | |
| Date | |
| Signature | |
