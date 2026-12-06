# POC – Validation d'un ordre de bourse par réauthentification Keycloak

## Objectif

Développer une application de démonstration permettant de tester la validation d'une opération sensible par ressaisie du mot de passe auprès de Keycloak.

Le cas métier est celui d'une plateforme de courtage en ligne sur laquelle un utilisateur souhaite passer un ordre d'achat d'actions.

L'objectif principal est de démontrer qu'il est possible de réauthentifier un utilisateur dans une popup sans perdre l'état de l'application Angular principale.

## Stack technique

- Angular, avec TypeScript et Angular Material.
- Java 17.
- Spring Boot et Spring Security.
- Maven.
- Keycloak 26.x.
- OpenID Connect Authorization Code Flow avec PKCE S256.
- H2 pour la persistance des opérations.
- Docker Compose.
- Playwright pour les tests end-to-end.
- Utiliser des versions stables et compatibles entre elles, explicitement fixées.

## Organisation du projet

Créer un monorepo contenant :

- frontend/ : application Angular.
- backend/ : application Spring Boot.
- keycloak/ : configuration du realm Keycloak.
- e2e/ : tests Playwright.
- docs/ : documentation et diagrammes.
- docker-compose.yml.
- README.md.
- AGENTS.md.

Le projet doit être autonome et ne nécessiter aucun service externe.

## 1. Configuration Keycloak

Créer un realm nommé `brokerage`.

Créer deux utilisateurs de démonstration :

- alice
- bob

Créer deux clients OIDC :

### Client brokerage-web

Client public utilisé par Angular pour l'authentification initiale.

- Standard Flow activé.
- PKCE S256 obligatoire.
- Direct Access Grants désactivé.
- Redirect URIs et Web Origins restrictives.

### Client brokerage-validation

Client confidentiel utilisé par le backend Spring Boot pour la validation des opérations sensibles.

- Standard Flow activé.
- PKCE S256.
- Direct Access Grants désactivé.
- Redirect URI spécifique au callback de validation.
- Browser Authentication Flow dédié si nécessaire.
- Vérification obligatoire du mot de passe lors de chaque validation.
- Configurer un contexte ACR spécifique nommé `order-validation` lorsque cela est possible avec le flux retenu.
- Ne pas autoriser la simple réutilisation de la session SSO comme preuve de validation.

La configuration Keycloak doit être automatisée et versionnée dans le projet.

Vérifier expérimentalement que deux validations successives imposent chacune une nouvelle vérification du mot de passe.

Ne pas supposer que la présence du claim ACR ou auth_time suffit à prouver la ressaisie du mot de passe sans vérifier le comportement réel du flux Keycloak.

## 2. Application Angular

L'application doit permettre à l'utilisateur de s'authentifier auprès de Keycloak.

Après authentification, afficher un portefeuille fictif comprenant les valeurs suivantes :

- Airbus
- TotalEnergies
- LVMH
- Crédit Agricole

Pour chaque valeur, afficher un cours fictif, une quantité détenue et un bouton Acheter.

Le clic sur Acheter ouvre un panneau latéral superposé au portefeuille, de type drawer ou overlay.

Le panneau permet de saisir :

- compte titres ;
- valeur ;
- sens de l'ordre ;
- quantité ;
- type d'ordre ;
- prix limite ;
- montant estimé.

L'état du panneau doit être conservé uniquement dans la mémoire du composant Angular.

Ne pas utiliser les paramètres d'URL, le localStorage ou le sessionStorage pour conserver les caractéristiques du formulaire d'ordre.

Le clic sur Valider doit :

1. Ouvrir une popup directement depuis le clic utilisateur afin d'éviter le blocage des popups.
2. Appeler le backend pour préparer l'ordre.
3. Récupérer l'identifiant de l'opération et l'URL de réauthentification.
4. Rediriger la popup vers Keycloak.
5. Désactiver la modification du formulaire.
6. Afficher un message Validation en cours.
7. Interroger le backend toutes les deux secondes.
8. Afficher le résultat de l'ordre dans le panneau existant.
9. Fermer la popup automatiquement lorsque cela est possible.

La page Angular principale ne doit jamais être rechargée ou redirigée pendant cette séquence.

Prévoir une isolation de la popup vis-à-vis de la fenêtre principale. Le fonctionnement ne doit pas dépendre de window.opener ni de postMessage.

Traiter le blocage des popups, leur fermeture manuelle et l'expiration de la validation.

## 3. Backend Spring Boot

Exposer les API suivantes :

- POST /api/orders/prepare
- GET /api/orders/{orderId}/status
- POST /api/orders/{orderId}/cancel
- GET /api/orders
- GET /reauth/callback

Les API métier doivent être protégées par Spring Security OAuth2 Resource Server.

Vérifier la signature, l'émetteur et l'audience des access tokens.

### Préparation de l'ordre

Lors de l'appel à POST /api/orders/prepare :

- Identifier l'utilisateur à partir de son access token.
- Vérifier les caractéristiques de l'ordre.
- Créer un ordre en attente de validation.
- Conserver les caractéristiques de l'ordre de manière immuable.
- Générer un identifiant unique.
- Générer state, nonce et code_verifier avec un générateur cryptographique sécurisé.
- Générer le code_challenge S256.
- Fixer une durée de validité de 120 secondes.
- Construire l'URL de réauthentification Keycloak.
- Retourner orderId et authorizationUrl.

La demande OIDC doit notamment contenir :

- client_id=brokerage-validation
- response_type=code
- scope=openid
- prompt=login
- max_age=0
- state
- nonce
- code_challenge
- code_challenge_method=S256
- redirect_uri

Demander également le contexte ACR requis selon la configuration Keycloak retenue.

### Callback OIDC

Le callback doit être entièrement géré par le backend.

Lors du retour de Keycloak :

- Retrouver la demande grâce au state.
- Vérifier son existence et son expiration.
- Traiter les erreurs OIDC.
- Empêcher la réutilisation de la demande.
- Échanger le code auprès de l'endpoint token de Keycloak.
- Utiliser le code_verifier enregistré lors de la préparation.
- Authentifier le client confidentiel.
- Vérifier l'ID Token avec une bibliothèque OIDC adaptée.
- Vérifier sa signature, iss, aud, exp et nonce.
- Vérifier que le sub correspond exactement à celui de l'utilisateur ayant préparé l'ordre.
- Vérifier que auth_time correspond à une authentification suffisamment fraîche.
- Vérifier le contexte ACR exigé.
- Tenir compte de la précision des timestamps et d'une tolérance d'horloge limitée.

Si tous les contrôles sont satisfaits, transmettre fictivement l'ordre à un service de passage d'ordres simulé.

La validation doit être consommée de manière atomique.

L'exécution doit être idempotente et ne jamais permettre deux transmissions du même ordre.

Ne jamais transmettre les tokens de réauthentification à Angular.

Ne jamais journaliser de mot de passe, de token complet, de code d'autorisation ou de code_verifier.

### États de l'ordre

Prévoir les états suivants :

- PENDING_AUTHENTICATION
- AUTHENTICATED
- SUBMITTING
- SUBMITTED
- REJECTED
- CANCELLED
- EXPIRED

Gérer correctement les accès concurrents et les courses entre annulation, expiration et validation.

L'annulation ne doit pas être possible si l'ordre a déjà été transmis.

Les endpoints de consultation et d'annulation doivent vérifier que l'ordre appartient à l'utilisateur authentifié.

## 4. Page de callback

Après le traitement du callback, retourner une page HTML minimale indiquant :

- Validation réussie.
- Validation refusée.
- Validation expirée.

La page doit inviter l'utilisateur à fermer la fenêtre si celle-ci ne peut pas être fermée automatiquement.

Ne pas afficher de token ou d'information sensible.

Le statut affiché par Angular doit toujours provenir du backend.

## 5. Écran de diagnostic

Ajouter un panneau technique dans Angular permettant de visualiser la cinématique du POC :

- identifiant de l'ordre ;
- état courant ;
- heure de création ;
- heure de réception du callback ;
- auth_time ;
- ACR reçu ;
- résultat de la vérification d'identité ;
- résultat de la vérification du nonce ;
- résultat de la vérification de fraîcheur ;
- heure de transmission de l'ordre.

Ne pas afficher les tokens complets ni les secrets.

Ce panneau est uniquement destiné à la démonstration.

## 6. Tests automatisés

Créer des tests unitaires Java, des tests d'intégration et des tests Playwright utilisant une véritable instance Keycloak.

Tester au minimum les scénarios suivants :

1. Authentification initiale réussie.
2. Préparation d'un ordre sans transmission immédiate.
3. Réauthentification réussie dans la popup.
4. Mauvais mot de passe : aucun ordre transmis.
5. Fermeture de la popup avant validation.
6. Expiration de la demande.
7. Authentification avec bob pour un ordre préparé par alice.
8. Tentative de réutilisation du callback.
9. State invalide.
10. Nonce invalide.
11. Auth_time trop ancien.
12. ACR insuffisant.
13. Deux validations successives imposant deux saisies de mot de passe.
14. Plusieurs clics sur Valider.
15. Deux callbacks concurrents.
16. Consultation d'un ordre appartenant à un autre utilisateur.
17. Conservation de l'état du panneau Angular pendant toute la réauthentification.
18. Tentative de suppression de prompt et max_age dans l'URL de réauthentification : vérifier que cela ne permet pas de contourner la politique.
19. Annulation concurrente avec la validation.
20. Session Angular expirée pendant la validation : documenter et tester la politique retenue.

Ne pas simuler Keycloak dans les tests end-to-end principaux.

Ne pas considérer un scénario comme validé si le test correspondant n'a pas réellement été exécuté.

## 7. Déploiement

Fournir un Docker Compose permettant de démarrer :

- Keycloak sur le port 8080.
- Spring Boot sur le port 8081.
- Angular sur le port 4200.

L'application doit être accessible à l'adresse :

http://localhost:4200

Utiliser des volumes, des healthchecks et un mécanisme d'initialisation automatique de Keycloak.

Gérer correctement les différences entre les URLs accessibles depuis le navigateur et celles utilisées par les conteneurs, notamment pour la validation de l'issuer OIDC.

Utiliser uniquement des identifiants fictifs de développement.

## 8. Documentation

Le README doit contenir :

- prérequis ;
- commandes de démarrage et d'arrêt ;
- identifiants de démonstration ;
- procédure de test manuel ;
- commandes d'exécution des tests ;
- architecture ;
- choix techniques ;
- configuration Keycloak ;
- limites du POC ;
- différences avec une architecture de production.

Fournir également des diagrammes Mermaid et PlantUML :

- architecture générale ;
- authentification initiale ;
- validation d'un ordre par popup ;
- cycle de vie d'un ordre.

## 9. Méthode de développement

Commencer par créer un fichier PLAN.md détaillant les étapes de réalisation.

Développer progressivement les composants.

Démarrer les services, exécuter les tests et corriger les problèmes rencontrés.

Ne pas se limiter à générer du code : vérifier que le projet fonctionne réellement.

Ne jamais désactiver une vérification de sécurité simplement pour faire passer un test.

Ne pas modifier de fichiers situés en dehors du projet sans autorisation.

À la fin, fournir la liste des tests réellement exécutés, leurs résultats et les éventuelles limitations restantes.