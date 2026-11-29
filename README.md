# Block Blast Bot 🤖🟦

Bot Android qui joue tout seul à **Block Blast** : il lit la grille à l'écran, calcule le meilleur enchaînement des 3 pièces et les fait glisser à ta place.

## 📥 Télécharger l'APK

👉 **https://github.com/poaups/BlockBlastBot/releases/latest**

(La page affiche la dernière version, fichier `BlockBlastBot-VX.apk`. GitHub recompile l'APK automatiquement à chaque modification du code.)

## Installation (Android 11 ou plus récent)

1. Ouvre le lien ci-dessus sur ton téléphone → télécharge → ouvre `BlockBlastBot.apk`.
   Autorise « installer des applis inconnues » pour ton navigateur si on te le demande.
2. Ouvre l'appli **Block Blast Bot** → bouton **Activer le bot (Accessibilité)** → *Applications installées* → **Block Blast Bot** → active-le.
   - **Si l'interrupteur est grisé** (« paramètre restreint ») : dans l'appli, bouton **Autoriser (paramètres restreints)** → menu **⋮** en haut à droite → **Autoriser les paramètres restreints**, puis recommence l'étape 2.
3. Une petite bulle noire **▶ START** apparaît en bas de l'écran.
4. Ouvre Block Blast, lance une partie, appuie sur **▶ START**.

Les premiers coups sont un peu plus lents : le bot garde le doigt une demi-seconde sur la case visée et prend une capture pour mesurer où le jeu affiche la pièce par rapport au doigt (« calibrage »). Ensuite il joue vite et revérifie sa visée régulièrement. Il s'arrête tout seul quand plus aucune pièce ne rentre.

## Réglages

- **Pause après chaque coup** : augmente-la si le bot joue avant la fin des animations.
- **Refaire la calibration** : si les pièces tombent à côté de la case visée (le bot se corrige aussi tout seul après chaque coup raté).
- La bulle se déplace en glissant sur son texte.

## Comment ça marche

| Fichier | Rôle |
|---|---|
| `core/Vision.java` | Repère la grille 8×8 et lit les cases + les 3 pièces à partir des pixels (toute résolution). |
| `core/Solver.java` | Essaie tous les ordres et toutes les positions des pièces (bitboard 64 bits) et note la grille finale : cases libres, trous isolés, régularité, place restante pour les grosses pièces (3×3, barres de 5, grands L), bonus lignes. |
| `BotService.java` | Service d'accessibilité : captures d'écran (Android 11+), gestes de glisser-déposer, calibration, bulle START/STOP. |
| `tools/Sim.java` | Simulateur pour tester/régler la stratégie sur PC. |

Le bot n'envoie aucune donnée et n'a pas besoin d'internet.

⚠️ Aucun bot ne peut garantir une partie infinie : les pièces sont aléatoires. Utiliser un bot peut aussi aller contre les conditions d'utilisation du jeu.
