# Validation d’un ordre par réauthentification Keycloak

Ce POC simule un achat d’actions. Après la connexion initiale, le portefeuille Angular reste ouvert pendant la ressaisie du mot de passe dans une popup. Le backend valide la preuve OIDC et inscrit la transmission fictive dans H2.

## Démarrage

Docker Engine avec Compose v2 suffit. Le premier démarrage télécharge les images et les dépendances. Les services fonctionnent ensuite localement. Les ports 4200, 8080 et 8081 doivent être libres.

```bash
docker compose up -d --build --wait
docker compose ps
```

Ouvrez http://localhost:4200. Utilisez `localhost` pour respecter les URI enregistrées dans Keycloak.

| Utilisateur | Mot de passe de démonstration |
|---|---|
| alice | `Alice-demo-42` |
| bob | `Bob-demo-42` |

```bash
docker compose down
```

Les volumes conservent le realm et les ordres. Keycloak importe le realm au premier démarrage. Pour réimporter une version modifiée, démarrez avec un nouveau volume Keycloak ou réinitialisez volontairement les données de démonstration avec `docker compose down -v`, qui supprime aussi les ordres.

## Proxy HTTP pour les builds Docker

Pour télécharger les dépendances Maven et npm via un proxy HTTP sans authentification, indiquez son nom d’hôte et son port. Le port par défaut est `8080`.

```bash
BUILD_PROXY_HOST=proxy.example.com BUILD_PROXY_PORT=3128 docker compose up -d --build --wait
```

Vous pouvez aussi définir ces variables dans un fichier `.env` local à côté de `docker-compose.yml`. Laissez `BUILD_PROXY_HOST` vide pour utiliser le démarrage standard. Le proxy doit être joignable depuis les conteneurs de build. Ces paramètres s’appliquent aux téléchargements de dépendances pendant le build. Docker gère séparément le téléchargement des images de base.

Avec Docker Engine sous Linux, si le proxy écoute sur `127.0.0.1` de la machine qui exécute le builder, utilisez le réseau de l’hôte pour les builds. Avec le réseau de build par défaut, `127.0.0.1` désigne le conteneur de build.

```bash
BUILD_NETWORK=host BUILD_PROXY_HOST=127.0.0.1 BUILD_PROXY_PORT=3128 docker compose up -d --build --wait
```

Si npm affiche `Exit handler never called!`, testez le tunnel HTTPS du proxy vers le registre depuis la machine qui exécute le builder, puis affichez les traces détaillées du build frontend.

```bash
curl --noproxy '' --proxy http://127.0.0.1:3128 --max-time 15 -v https://registry.npmjs.org/-/ping
BUILD_NETWORK=host BUILD_PROXY_HOST=127.0.0.1 BUILD_PROXY_PORT=3128 \
  docker compose --progress=plain build frontend
```

Sous WSL avec Docker Desktop et un proxy lancé côté Windows, utilisez `BUILD_PROXY_HOST=host.docker.internal` et `BUILD_NETWORK=default`. Si Docker Engine et le proxy tournent tous les deux dans WSL, utilisez la commande ci-dessus avec `BUILD_NETWORK=host`. Avec Docker Engine dans WSL en mode NAT et un proxy lancé côté Windows, utilisez une adresse Windows joignable depuis WSL sur laquelle le proxy écoute.

## Registre npm Nexus authentifié

Créez un fichier local `.npmrc.nexus` à la racine du projet. Utilisez l’URL complète du dépôt npm Nexus, avec le slash final. Pour un jeton Bearer, utilisez la configuration suivante en remplaçant le nom d’hôte, le chemin et la valeur du jeton.

```ini
registry=https://nexus.example.com/repository/npm-group/
//nexus.example.com/repository/npm-group/:_authToken=JETON_NEXUS
```

Si votre Nexus utilise l’authentification Basic, remplacez la ligne `_authToken` par `//nexus.example.com/repository/npm-group/:_auth=IDENTIFIANTS_EN_BASE64`, avec la valeur Base64 de `utilisateur:mot_de_passe`.

```bash
docker compose -f docker-compose.yml -f docker-compose.nexus.yml up -d --build --wait
```

`BUILD_NPMRC_FILE` permet d’utiliser un fichier existant, par exemple `$HOME/.npmrc`. Compose monte le fichier en secret pendant `npm ci`. npm redirige les URL du registre public présentes dans le fichier de verrouillage vers Nexus. Si vous modifiez le registre ou voulez vérifier de nouveaux identifiants, relancez le build de `frontend` avec `--no-cache` et les mêmes fichiers Compose. Pour installer les dépendances Playwright depuis `e2e`, lancez `npm ci --userconfig=../.npmrc.nexus`.

## Démonstration manuelle

[![Voir la démonstration vidéo sur YouTube](https://i.ytimg.com/vi/3mq9keiMNLM/hqdefault.jpg)](https://youtu.be/3mq9keiMNLM)

1. Connectez-vous avec Alice. Achetez Airbus, choisissez un ordre à cours limité, puis saisissez une quantité et un prix.
2. Cliquez sur **Valider** et observez le statut **Validation en cours** dans le drawer. Le login d’Alice est prérempli dans la popup. Saisissez son mot de passe.
3. Vérifiez le statut **Ordre transmis**, les valeurs saisies et les données du panneau **Diagnostic**. Fermez le drawer et recommencez. La deuxième popup redemande le mot de passe même avec une session SSO active.
4. Essayez un mot de passe erroné, puis fermez la popup. L’ordre est annulé lorsque le backend reçoit la demande d’annulation. En laissant la popup ouverte, l’ordre expire après 120 secondes.
5. Pour vérifier l’identité, préparez un ordre avec Alice et tentez de vous authentifier avec Bob. Keycloak peut refuser le changement de compte lorsque son cookie SSO est présent. Le test Playwright utilise un contexte navigateur isolé pour vérifier que le backend refuse également un ID Token valide émis pour Bob.
6. Si le navigateur bloque la popup, autorisez les fenêtres contextuelles pour le site puis cliquez de nouveau sur **Valider**.

## Architecture et configuration

- Angular 20.3, Angular Material 20.2 et Keycloak JS exécutent le flux Authorization Code avec PKCE S256 pour `brokerage-web`. Son jeton d’accès porte l’audience `brokerage-api`. Les valeurs du formulaire vivent dans le composant. La popup est ouverte au clic et son lien vers la fenêtre principale est coupé avant la navigation.
- Spring Boot 3.5 sur Java 17 valide la signature, l’émetteur, l’audience et les échéances des jetons d’accès. Les routes de statut, d’annulation et de liste filtrent par `sub`. Le montant est calculé par le serveur avec des cours fictifs ou le prix limite fourni.
- Le realm [brokerage](keycloak/brokerage-realm.json) configure un flux navigateur dédié avec un formulaire d’identifiants obligatoire pour le client confidentiel `brokerage-validation`. Le backend fournit à Keycloak un `login_hint` issu du jeton d’accès vérifié pour préremplir le login. Le sujet de l’ID Token reste la référence pour vérifier l’identité. Le flux dédié n’a pas d’authentificateur cookie SSO. Le client désactive les autres modes de délivrance et son mapper ajoute `acr=order-validation` à l’ID Token. Le mapper étiquette ce flux et la vérification expérimentale de la ressaisie fait partie de la suite Playwright, y compris sans `prompt` et `max_age`.
- Le navigateur utilise `http://localhost:8080` pour Keycloak. Le backend utilise `http://keycloak:8080` pour l’échange de code et le JWKS tout en exigeant l’émetteur public exact `http://localhost:8080/realms/brokerage`.
- Le callback consomme le `state` sous verrou H2 avant l’échange de code. Il vérifie l’ID Token avec Nimbus via Spring Security, puis compare le nonce, le sujet, l’ACR et `auth_time`. La comparaison admet une seconde liée à la précision du claim et deux secondes d’avance d’horloge. Une seconde transaction arbitre la validation, l’annulation et l’expiration. Elle inscrit l’ordre dans un registre de transmissions dont la clé primaire est l’identifiant de l’ordre. `AUTHENTICATED` et `SUBMITTING` sont des états internes à cette transaction.
- Angular interroge le backend toutes les deux secondes, sans message transmis par la popup. Le callback affiche un résultat générique et tente de se fermer. Les jetons de réauthentification restent au backend.
- Un jeton Angular expiré suspend le suivi sur HTTP 401 et conserve le drawer. **Reprendre le suivi** renouvelle le jeton via Keycloak sans navigation si la session permet encore un rafraîchissement. Après une fin de session Keycloak, l’utilisateur peut relancer explicitement la connexion. Un ordre déjà préparé peut être validé jusqu’à son échéance si la preuve de réauthentification correspond au sujet initial.

Les [diagrammes Mermaid](docs/architecture.md) et leurs équivalents [PlantUML](docs/architecture.puml) décrivent les flux et les états.

## Tests

Avec Maven 3.9 et Java 17, puis Node.js 22 pour Playwright.

```bash
mvn -B -f backend/pom.xml test
docker compose up -d --build --wait
cd e2e
npm ci
npx playwright install chromium
npm test
```

Les parcours navigateur utilisent le Keycloak de Compose. Le scénario d’expiration attend le délai réel de 120 secondes. Laissez `VALIDATION_TTL` à sa valeur par défaut.

Sous Linux, on peut aussi utiliser les images des outils.

```bash
docker run --rm --user "$(id -u):$(id -g)" -v "$PWD/backend:/app" -w /app \
  maven:3.9.11-eclipse-temurin-17 mvn -B -ntp -Dmaven.repo.local=/tmp/broker-m2 test
docker run --rm --network host --ipc=host --user "$(id -u):$(id -g)" \
  -e npm_config_cache=/tmp/npm-cache -v "$PWD/e2e:/app" -w /app \
  mcr.microsoft.com/playwright:v1.56.1-noble sh -c 'npm ci && npm test'
```

## Résultats vérifiés le 6 décembre 2026

| Suite | Résultat et scénarios exécutés |
|---|---|
| Maven, tests unitaires | 5 réussites. Preuve fraîche à la seconde près, nonce invalide, authentification ancienne ou future, ACR insuffisant et sujet différent. |
| Maven, intégration Spring et H2 | 5 réussites. API sans jeton et state inconnu, callbacks concurrents avec une seule transmission, contrôle du propriétaire et annulation pendant l’échange, expiration pendant l’échange et diagnostic de rejet sans transmission. |
| Playwright, Chromium et Keycloak 26.8.2 | 9 réussites. Connexion et préparation, deux ressaisies successives avec conservation du drawer, mauvais mot de passe et fermeture manuelle, popup bloquée et clics multiples, refus de Bob et isolation des ordres, absence de `prompt` et `max_age` avec SSO actif, state inconnu et callback concurrent ou rejoué, annulation concurrente, fin de session Keycloak, expiration du jeton et de l’ordre. |
| Docker Compose et diagrammes | Trois services sains. Les quatre diagrammes Mermaid et les quatre diagrammes PlantUML passent leurs vérifications de syntaxe. |

## Limites du POC

Les cours, comptes et transmissions sont fictifs. Keycloak fonctionne en mode développement et HTTP avec des mots de passe et un secret de test versionnés. H2 est local à une seule instance. Le panneau de diagnostic expose uniquement des horodatages et résultats de vérification au propriétaire. La suite navigateur cible Chromium. Selon le navigateur et la page affichée, la fermeture automatique de la popup peut nécessiter une fermeture manuelle.

Un déploiement de production demanderait notamment TLS, des secrets gérés et renouvelables, un stockage partagé avec migrations et sauvegardes, ainsi qu’une politique de session adaptée au courtage. Un courtier externe nécessiterait une transmission durable, une clé d’idempotence acceptée par le destinataire et la réconciliation des réponses incertaines. Les états intermédiaires devraient alors devenir observables et récupérables après interruption.
