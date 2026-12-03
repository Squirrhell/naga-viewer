# Naga-Viewer

Naga-Viewer diffuse l'écran d'un PC Windows vers une tablette ou un téléphone Android sur le
même réseau local. Le dépôt contient le serveur Windows et le client Android.

## Installation rapide

Les versions prêtes à l'emploi sont destinées à être publiées dans les **GitHub Releases** du
dépôt. Une release contient :

- `Naga-Viewer-Setup-win-x64.exe` : installateur Windows avec assistant.
- `Naga-Viewer-Client-debug.apk` : application Android installable pour les tests.
- éventuellement `Naga-Viewer-Server-win-x64.zip` : version portable du serveur.

Si aucune release n'est disponible, voir [Compiler les fichiers de partage](#compiler-les-fichiers-de-partage).

### PC Windows

1. Télécharger et lancer `Naga-Viewer-Setup-win-x64.exe`, puis suivre les étapes de l'assistant.
2. Lancer Naga-Viewer depuis le menu Démarrer ou le raccourci créé sur le Bureau.
3. Si le pare-feu Windows le demande, autoriser l'application sur les réseaux **privés**.
4. Choisir l'écran puis activer le partage. Garder sous la main le PIN, l'adresse réseau et
   l'empreinte TLS affichés.

Le serveur fonctionne sous Windows 10/11 64 bits. L'installateur est autonome : .NET n'a pas besoin
d'être installé sur le PC de destination. L'installation est effectuée dans le profil utilisateur et
ne demande pas de droits administrateur.

### Tablette ou téléphone Android

1. Télécharger `Naga-Viewer-Client-debug.apk` et l'ouvrir depuis **Fichiers** ou **Téléchargements**.
2. Si Android le demande, autoriser l'installation d'applications provenant de cette source, puis
   installer Naga-Viewer.
3. Connecter l'appareil au même réseau local que le PC et ouvrir l'application.
4. Choisir le serveur détecté, ou entrer son adresse IPv4 et son port (par exemple
   `192.168.1.25:5000`). À la première connexion, comparer l'empreinte affichée par Android à
   celle de la fenêtre Windows avant de l'approuver, puis saisir le PIN.

Le client nécessite Android 8.0 ou ultérieur. Le PIN peut être mémorisé sur la tablette sous forme
chiffrée; l'empreinte du certificat est épinglée. Si le serveur renouvelle son certificat, comparez
la nouvelle empreinte; s'il renouvelle son PIN, l'application le redemandera.

## Utilisation

- **Démarrer le partage** : dans la fenêtre Windows, sélectionner l'écran puis activer le partage.
- **Arrêter ou quitter** : fermer/minimiser la fenêtre la masque dans la zone de notification.
  Son menu permet d'ouvrir l'interface, d'activer/désactiver le partage ou de quitter.
- **Démarrage Windows** : l'option correspondante se trouve dans les paramètres du serveur. Au
  démarrage de session, l'application est masquée dans la zone de notification et le partage reste
  désactivé.
- **Plein écran Android** : utiliser le bouton en haut de l'écran du flux. Toucher l'image ou
  appuyer sur Retour quitte le plein écran; la flèche de l'application revient à la liste.
- **Découverte** : le client recherche le serveur automatiquement. Si aucun serveur n'apparaît,
  vérifier le réseau et le pare-feu, puis utiliser la connexion manuelle par adresse IP.

Les deux appareils doivent être sur le même réseau local. Le flux est chiffré en HTTPS avec un
certificat auto-signé; à la première connexion, comparer l'empreinte présentée sur Android à celle
affichée sur le PC. Ne pas approuver une empreinte différente et ne pas exposer le port du serveur
à Internet.