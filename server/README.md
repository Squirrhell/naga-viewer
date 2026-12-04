# SpaceDesk MVP : serveur Windows

Projette un écran d'un PC Windows vers un smartphone ou une tablette Android via le Wi-Fi local.
Cette première version diffuse un **miroir d'écran** en H.264 sur UDP. L'établissement de session
reste authentifié par HTTPS/PIN. Elle ne remplace pas encore un vrai écran étendu (voir « Limites »).

> L'application ouvre une petite fenêtre Windows permettant de sélectionner l'écran et d'activer
> ou d'arrêter le partage.

---

## 1. Prérequis

| Élément | Détail |
|---|---|
| Système | Windows 10 ou 11 (la Desktop Duplication API n'existe que sous Windows) |
| SDK | .NET 11 SDK : https://dotnet.microsoft.com/download |
| Réseau | PC et téléphone sur le **même réseau local** |

Vérifier l'installation du SDK : `dotnet --version` doit afficher 11.x.

## 2. Installation et lancement

1. Ouvrir un terminal (CMD) dans le dossier `server`.
2. Compiler : `dotnet build -c Release`
3. Lancer l'application : `dotnet run -c Release`
4. Dans la fenêtre **Naga-Viewer**, choisir l'écran à partager puis cliquer sur **Activer le partage**.
5. Si Windows affiche une demande du pare-feu, autoriser l'accès sur les réseaux privés.
6. Dans l'application Android, choisir le serveur. Lors de la première connexion, comparer
   l'empreinte TLS affichée par le client avec celle affichée dans la fenêtre Windows et ne
   l'approuver que si elles correspondent; saisir ensuite le PIN.

Le serveur est une application Windows sans fenêtre de console. L'exécutable compilé se trouve dans
`bin\Release\net11.0-windows\Naga-Viewer.Server.exe`.
Une fois le partage activé, le PIN, les adresses HTTPS et l'empreinte TLS SHA-256 sont affichés
dans la carte **Connexion**. Cette empreinte sert à vérifier l'identité du serveur sur la tablette.

Fermer ou minimiser la fenêtre masque l'application dans la zone de notification Windows. Son menu
permet de rouvrir l'interface, d'activer ou désactiver le partage et de quitter l'application.
**Quitter** arrête proprement le serveur. Dans **Paramètres**, l'option **Démarrer avec Windows**
permet de lancer Naga-Viewer en arrière-plan à l'ouverture de session; le partage reste désactivé
jusqu'à son activation explicite.

L'écran peut aussi être changé dans la liste pendant que le partage est actif; le flux bascule sans
redémarrer le serveur.
Quand le partage est actif, le serveur annonce le service mDNS `_naga-viewer._tcp` pour être trouvé
par le client Android. Si le réseau bloque mDNS, utilisez l'adresse IP affichée dans la fenêtre.

### Règle de pare-feu manuelle (si la fenêtre n'est pas apparue)
PowerShell en administrateur :
```
netsh advfirewall firewall add rule name="SpaceDesk MVP" dir=in action=allow protocol=TCP localport=5000 profile=private
netsh advfirewall firewall add rule name="Naga-Viewer H264 UDP" dir=in action=allow protocol=UDP localport=5001 profile=private
```
Pour la supprimer plus tard :
```
netsh advfirewall firewall delete rule name="SpaceDesk MVP"
netsh advfirewall firewall delete rule name="Naga-Viewer H264 UDP"
```
Le port UDP vidéo vaut toujours le port HTTPS configuré plus un (5001 par défaut).
Si l'application a déjà été autorisée dans le pare-feu, vérifiez tout de même que la règle UDP
est présente : le flux vidéo ne passe plus sur la connexion HTTPS/TCP.

## 3. Configuration (`appsettings.json`)

| Clé (`Stream`) | Défaut | Rôle |
|---|---|---|
| `Port` | 5000 | Port TCP du serveur |
| `Fps` | 30 | Nombre maximal d'images par seconde envoyées |
| `Quality` | 85 | Qualité H.264 (1 à 100). Plus haut = plus net mais plus de débit |
| `MaxWidth` | 1280 | Largeur maximale de l'image envoyée (0 = résolution native) |
| `Pin` | vide | Code d'accès. Vide = 6 chiffres aléatoires à chaque démarrage |

Les valeurs peuvent aussi être surchargées en ligne de commande, par exemple :
`dotnet run -c Release -- --Stream:Fps=20 --Stream:Quality=60 --Stream:Pin=123456`

Les paramètres **FPS cible**, **largeur maximale** et **qualité vidéo H.264** sont également modifiables
dans **Paramètres** de l'application. Le bouton **Enregistrer** les applique immédiatement et les
conserve dans `%LOCALAPPDATA%\Naga-Viewer\settings.json` pour les prochains démarrages. Une largeur
de `0` conserve la résolution native de l'écran. Les variables d'environnement et arguments de
ligne de commande gardent la priorité sur ces réglages enregistrés.

## 4. Comment ça fonctionne

### Vue d'ensemble
```
 Écran Windows
      │  Desktop Duplication API (DXGI, GPU)
      ▼
 Texture « staging » (copie lisible par le CPU)
      │  pixels BGR bruts (+ réduction à MaxWidth)
      ▼
 FFmpeg/libx264 ──► H.264 ──► UDP ──► Application Android
```

### Diagrammes de flux

Les diagrammes ci-dessous sont écrits en [Mermaid](https://mermaid.js.org/). Ils s'affichent
automatiquement sur GitHub/GitLab et dans VS Code (aperçu Markdown avec l'extension
« Markdown Preview Mermaid Support »). Le schéma ASCII ci-dessus sert de secours.

#### a) Chaîne de traitement complète

```mermaid
flowchart LR
    subgraph PC["PC Windows"]
        direction LR
        S["Écran Windows"] -->|"Desktop Duplication (DXGI, GPU)"| ST["Texture staging (lisible par le CPU)"]
        ST -->|"Pixels BGR bruts + réduction à MaxWidth"| F["FFmpeg/libx264"]
        F -->|"H.264 Annex B"| U["Transport UDP"]
        K["Serveur HTTPS Kestrel"] -->|"Session + jeton"| U
    end
    U -->|"Wi-Fi"| T["Application Android (MediaCodec)"]
    T -.->|"GET /session?pin=..."| K
```

#### b) Boucle de capture (`CaptureService`)

```mermaid
flowchart TD
    A(["Démarrage de la boucle"]) --> B{"Au moins un viewer ?"}
    B -- "Non" --> B1["Pause 100 ms"] --> B
    B -- "Oui" --> C{"Capture initialisée ?"}
    C -- "Non" --> C1["Créer device D3D11, duplication et texture staging"] --> D
    C -- "Oui" --> D["AcquireNextFrame (délai maximum = 100 ms)"]
    D --> E{"Résultat ?"}
    E -- "Nouvelle image" --> F["Copier vers staging, état = modifié, ReleaseFrame"] --> H
    E -- "Timeout (écran statique)" --> H
    E -- "AccessLost" --> G["Détruire la capture, attendre 50 ms"] --> B
    H{"Modifié et intervalle FPS écoulé ?"}
    H -- "Non" --> B
    H -- "Oui" --> I["Map staging, réduire si &gt; MaxWidth, convertir en BGR brut"]
    I --> J["Écrire les pixels dans FFmpeg"] --> B
```

#### c) Séquence d'une session de visualisation

```mermaid
sequenceDiagram
    participant T as Application Android
    participant K as Serveur HTTPS (Kestrel)
    participant H as Hub UDP H.264
    participant C as CaptureService
    participant F as FFmpeg/libx264
    participant G as GPU (DXGI)

    T->>K: GET /session?pin=XXXXXX
    K-->>T: Port UDP + jeton temporaire
    T->>H: JOIN (jeton)
    H->>H: AddViewer()
    Note over C: Viewers supérieur à 0 : la capture démarre
    loop Tant que le viewer est connecté
        C->>G: AcquireNextFrame
        G-->>C: Texture de l'écran
        C->>C: Copie staging, réduction et conversion BGR
        C->>F: Pixels bruts
        F-->>H: H.264 Annex B
        H-->>T: Paquets UDP H.264
    end
    T->>H: LEAVE
    H->>H: RemoveViewer()
    Note over C: Plus de viewer : capture en pause
```

### Étape par étape

**1. Capture (`CaptureService.cs`).**
Au premier viewer connecté, le service crée un périphérique Direct3D 11 sur la carte graphique qui
pilote l'écran sélectionné, puis demande à DXGI de « dupliquer » cette sortie. DXGI fournit à chaque
changement d'image une texture GPU. Le service la copie dans une texture « staging », seule
catégorie de texture que le CPU peut lire. Si l'écran est changé dans l'interface, le service libère
la duplication et initialise celle du nouvel écran sans interrompre Kestrel.

**2. Régulation du débit.**
La boucle appelle `AcquireNextFrame` avec un délai borné à 100 ms (ou moins si l'intervalle
`1000 / Fps` est plus court), afin de réagir rapidement à un arrêt ou à un changement d'écran.
Trois cas :
- une nouvelle image est disponible : copie vers la texture staging, l'état passe à « modifié » ;
- délai écoulé sans nouveauté : on ne fait rien (l'écran est statique) ;
- si l'état est « modifié » et que l'intervalle est écoulé, on encode et on publie.

Ce mécanisme garantit que la **dernière** modification est toujours envoyée, même si l'écran
devient immobile juste après, et qu'on n'encode jamais plus de `Fps` images par seconde.
Les mises à jour du seul curseur (`LastPresentTime == 0`) sont ignorées.

**3. Encodage sans compression intermédiaire.**
La texture staging est lue (`Map`), réduite si nécessaire à `MaxWidth`, puis convertie en pixels BGR
bruts. FFmpeg reçoit ces pixels directement sur son entrée standard : aucun JPEG n'est produit entre
la capture et l'encodage H.264. `Quality` règle le CRF de libx264; une valeur plus élevée améliore
l'image au prix d'un débit réseau plus important.

**4. Protocole réseau.**
`GET /session` authentifie la tablette par PIN et lui fournit un port UDP ainsi qu'un jeton temporaire.
Après JOIN, FFmpeg encode les images en H.264 Annex B et le hub les fragmente en datagrammes UDP.
Android assemble les unités d'accès et les décode avec MediaCodec.

**5. Économie de ressources.**
Le compteur de viewers (`FrameHub.Viewers`) active la capture au premier JOIN et la met en pause
à la dernière déconnexion.

**6. Reprise sur incident.**
Si DXGI signale `AccessLost` (changement de résolution, écran de sécurité UAC, verrouillage de la
session, changement d'écran principal), la capture est détruite puis recréée automatiquement. La
application Android peut se reconnecter seule en cas d'interruption du flux.

**7. Sécurité.**
Kestrel chiffre les connexions avec TLS. Le certificat auto-signé est créé et conservé dans le
magasin de certificats personnel de l'utilisateur Windows. La tablette compare son empreinte
SHA-256 à celle affichée sur le PC lors de la première connexion; l'application mémorise ensuite
cette empreinte et refuse tout certificat dont l'empreinte diffère. Toutes les routes exigent également le
paramètre `?pin=`; sa comparaison est faite en temps constant.

### Endpoints

| Route | Rôle |
|---|---|
| `/session?pin=…` | Création de session H.264; retourne le port UDP et un jeton temporaire |

### Structure du projet

| Fichier | Contenu |
|---|---|
| `Program.cs` | Démarrage de l'application Windows |
| `MainForm.cs` | Sélection dynamique de l'écran et commandes d'activation/arrêt |
| `SharingServer.cs` | Démarrage/arrêt Kestrel, middleware PIN et endpoints |
| `DisplaySelection.cs` | Sélection d'écran partagée avec le service de capture |
| `CaptureService.cs` | Capture DXGI, alimentation raw de FFmpeg, reprise sur erreur |
| `UdpH264Hub.cs` | Sessions, encodage FFmpeg/libx264 et transport vidéo UDP |
| `FrameHub.cs` | Compteur de viewers connectés |
| `appsettings.json` | Configuration par défaut |
| `CLAUDE.md` | Contexte du projet pour Claude Code |

## 5. Réglages de performance

- Un **PC en Ethernet** et un téléphone en **Wi-Fi 5 GHz** (ou Wi-Fi 6) donnent le meilleur résultat.
- Si l'image saccade : baisser `Quality` (50-60), `MaxWidth` (960) ou `Fps` (15-20).
- Le débit dépend beaucoup du contenu : un bureau statique consomme très peu, une vidéo plein
  écran beaucoup plus (de l'ordre de plusieurs dizaines de Mbit/s à 30 FPS en haute qualité).
- Le H.264 est encodé par FFmpeg/libx264 et transporté sur UDP avec ACK applicatifs JOIN/ALIVE/LEAVE.

## 6. Dépannage

| Symptôme | Causes probables et solutions |
|---|---|
| Le client ne trouve pas le serveur | Pare-feu (voir règle manuelle), réseau Windows classé « Public » (le passer en « Privé »), téléphone sur un autre réseau, « isolation des clients » activée sur la box ou le point d'accès |
| « PIN requis » (401) | PIN absent ou faux dans l'URL. Utiliser une adresse affichée dans la fenêtre |
| Écran noir ou figé | Écran verrouillé ou invite UAC (la capture reprend ensuite toute seule), ou aucune modification récente de l'écran. Changer d'écran dans la fenêtre force la réinitialisation de la capture |
| Erreur au démarrage de la capture | Session Bureau à distance (RDP) : la duplication ne fonctionne en général pas dans ce cas. Essayer en session locale. Vérifier aussi le pilote graphique |
| Erreurs de compilation Vortice | Les signatures d'API varient entre versions de Vortice 3.x. Noter le message d'erreur et ajuster l'appel concerné (voir `CLAUDE.md`) |
| Plusieurs adresses affichées | Une par interface réseau active. Choisir celle du réseau Wi-Fi/Ethernet partagé avec le téléphone |
| Retard important | Voir « Réglages de performance » |

## 7. Sécurité

- Le flux et le PIN sont chiffrés en **HTTPS**. Le certificat est auto-signé : vérifiez son
  empreinte sur le PC avant de l'approuver sur Android.
- Le PIN limite l'accès d'un curieux du réseau mais n'est pas une protection forte (pas de limite
  de tentatives).
- N'exposez pas le port 5000 sur Internet (pas de redirection de port sur la box).

## 8. Limites actuelles

- Miroir d'un écran choisi (pas d'écran étendu).
- Pas de curseur dans l'image, pas de contrôle tactile ni clavier.
- Un seul écran à la fois; l'écran peut être sélectionné ou changé depuis l'interface.
- H.264 via UDP, avec un léger coût CPU côté encodeur Windows.

## 9. Suite prévue

Découverte automatique des PC, client Android natif (Kotlin) avec décodage matériel, passage au
H.264, contrôle tactile, puis écran étendu via un pilote d'affichage virtuel (IddCx) existant.
Le détail est dans `CLAUDE.md`.
