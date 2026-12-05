# Naga-Viewer Android

Client Android natif en Kotlin. Il recherche les serveurs Naga-Viewer en mDNS/DNS-SD
(`_naga-viewer._tcp`) et propose une connexion manuelle par adresse IP si la découverte
n'est pas disponible. Après connexion réussie, le PIN peut être mémorisé de façon chiffrée
sur la tablette pour les connexions suivantes.

## Projet

Le projet Gradle Kotlin DSL se trouve dans `client/`. Le module `app` utilise Android SDK
35 (Android 15), prend en charge Android 8.0/API 26 et versions ultérieures, et compile
avec Java/Kotlin 17.

## Préparer l'environnement Windows

1. Installer Android Studio et un JDK 17.
2. Dans Android Studio, ouvrir **More Actions > SDK Manager** depuis l'écran d'accueil,
   ou **Tools > SDK Manager** dans un projet.
3. Dans **SDK Platforms**, installer **Android 15.0 (API 35)**.
4. Dans **SDK Tools**, installer **Android SDK Build-Tools 35.0.0**, **Android SDK
   Platform-Tools** et **Android SDK Command-line Tools (latest)**, puis appliquer les
   changements et accepter les licences.
5. Dans **Settings > Build, Execution, Deployment > Build Tools > Gradle**, choisir le
   JDK 17 dans **Gradle JDK**. Cette version est requise par la configuration Kotlin du
   projet; le JDK intégré à Android Studio peut être plus récent.

Le SDK Manager affiche l'emplacement du SDK installé. Le chemin par défaut sous Windows
est `%LOCALAPPDATA%\Android\Sdk`.

Android Studio enregistre ce chemin dans `client/local.properties`, fichier local ignoré
par Git. Si Gradle indique que le SDK est introuvable, ouvrez le projet dans Android Studio
pour générer ce fichier ou renseignez-y le chemin affiché par le SDK Manager. Ne versionnez
pas ce fichier, car son chemin dépend de la machine.

## Compiler et tester

Depuis le dossier `client`, dans CMD :

```bat
gradlew.bat testDebugUnitTest
gradlew.bat assembleDebug
```

L'APK debug est créé dans `app\build\outputs\apk\debug\app-debug.apk`.

## Tester sur un appareil

Lancer l'application sur un appareil Android connecté au même réseau local que le PC.
Activer le partage dans l'application Windows et choisir le serveur découvert. À la première
connexion, comparer l'empreinte SHA-256 affichée par Android avec celle de la fenêtre Windows;
ne l'approuver que si elles correspondent, puis saisir le PIN.
L'option de mémorisation est cochée par défaut; le PIN est chiffré avec une clé conservée dans
Android Keystore et l'empreinte du certificat est épinglée sur la tablette. Si le serveur renouvelle
son certificat, l'application demande une nouvelle vérification; s'il renouvelle son PIN, elle
redemande le nouveau code.
Dans l'écran du flux, le bouton en haut active le plein écran et masque l'en-tête; toucher l'image
ou utiliser Retour quitte le plein écran. La flèche de l'application revient à la liste des serveurs.
Pendant que le panneau du flux est affiché, l'écran reste allumé; cette protection est retirée en
quittant le flux ou en mettant l'application en arrière-plan.

Pour la connexion manuelle, entrer l'adresse IPv4 du PC, par exemple `192.168.1.25:5000`,
puis vérifier l'empreinte affichée dans l'application Windows avant de l'approuver et saisir le PIN.
Cette option sert de secours si le réseau bloque le multicast mDNS.

La page et les endpoints navigateur côté serveur restent en place jusqu'à la validation du client
Android sur un appareil.
