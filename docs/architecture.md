# Diagrammes

## Architecture générale

```mermaid
flowchart LR
    W["Navigateur • Angular :4200"]
    P["Popup isolée"]
    K["Keycloak :8080"]
    B["Spring Boot :8081"]
    H[("H2 • ordres et registre simulé")]
    W -->|"OIDC + PKCE"| K
    W -->|"API + bearer"| B
    W -->|Ouverture au clic| P
    P -->|Formulaire obligatoire| K
    P -->|Callback| B
    B -->|"Échange de code et JWKS via réseau Compose"| K
    B --> H
```

## Authentification initiale

```mermaid
sequenceDiagram
    actor U as Utilisateur
    participant A as Angular
    participant K as Keycloak
    U->>A: Se connecter
    A->>K: Authorization Code + PKCE S256
    U->>K: Saisit ses identifiants
    K-->>A: Redirection avec code
    A->>K: Code et code_verifier
    K-->>A: Jetons du client public
    A-->>U: Affiche le portefeuille
```

## Validation par popup

```mermaid
sequenceDiagram
    actor U as Utilisateur
    participant A as Angular
    participant P as Popup
    participant B as Spring Boot
    participant K as Keycloak
    participant H as H2
    U->>A: Valider
    A->>P: Ouvre et coupe opener
    A->>B: POST /api/orders/prepare
    B->>H: Inscrit l’ordre et la demande OIDC
    B-->>A: orderId + authorizationUrl
    A->>P: Navigue vers l’URL OIDC
    P->>K: Requête PKCE client validation
    U->>K: Ressaisit son mot de passe
    K-->>P: Redirection avec code et state
    P->>B: GET /reauth/callback
    B->>H: Consomme state sous verrou
    B->>K: Code + verifier + authentification client
    K-->>B: ID Token
    B->>B: Vérifie signature, claims et fraîcheur
    B->>H: Arbitre la transition et transmet fictivement
    B-->>P: Résultat HTML et fermeture
    A->>B: GET status toutes les 2 secondes
    B-->>A: État de l’ordre
```

## Cycle de vie

```mermaid
stateDiagram-v2
    [*] --> PENDING_AUTHENTICATION
    PENDING_AUTHENTICATION --> AUTHENTICATED : preuve vérifiée
    AUTHENTICATED --> SUBMITTING
    SUBMITTING --> SUBMITTED : écriture du registre
    PENDING_AUTHENTICATION --> REJECTED : preuve invalide
    PENDING_AUTHENTICATION --> CANCELLED : annulation autorisée
    PENDING_AUTHENTICATION --> EXPIRED : délai écoulé
    SUBMITTED --> [*]
    REJECTED --> [*]
    CANCELLED --> [*]
    EXPIRED --> [*]
```
