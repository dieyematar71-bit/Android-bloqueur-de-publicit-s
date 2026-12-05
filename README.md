# Bouclier Pub VPN (Android)

Application Android légère permettant de bloquer les publicités et trackers au sein des autres applications via un service VPN local (`VpnService`) effectuant un filtrage DNS hors ligne.

## Compilation et publication automatique (GitHub Releases)

1. Poussez ce dossier à la racine de votre dépôt GitHub (branche `main`).
2. GitHub Actions compile automatiquement l'APK et crée une **Release** dans la section **Releases** (à droite de la page du dépôt).
3. Téléchargez directement le fichier **`Bouclier-Pub-VPN.apk`** depuis la dernière Release (sans avoir besoin de dézipper un artefact).
4. Installez l'APK sur votre téléphone Android.
5. **Important :** Dans les paramètres Android (*Réseau et Internet → DNS privé*), sélectionnez **Désactivé** afin que le filtrage DNS local intercepte bien les requêtes.
