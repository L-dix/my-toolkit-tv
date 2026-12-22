# À faire à la prochaine visite (TV)

Nouveau : **le lecteur vidéo de Toolkit** (tuile « Vidéos PC »). Il lit le dossier partagé du PC en Wi-Fi, avec les décodeurs de la TV (fluide comme le lecteur natif). Il passe la main à VLC tout seul quand la TV ne sait pas décoder un fichier.
**Pas encore testé sur la TV** : c'est le but de la visite.

## 0. Ce qui a changé le 22/12 (« ce PC ne partage aucun dossier »)
- Cause trouvée : Windows 11 (24H2) exige par défaut la **signature SMB**. La bibliothèque SMB de Toolkit refusait alors la connexion invité, alors que VLC passe outre.
- Toolkit fait maintenant comme VLC : invité « Guest » sans mot de passe, d'abord signé, puis non signé. Il garde la manière qui marche.
- « PARTAGE TV » fait partie des noms essayés si le PC ne donne pas la liste de ses dossiers. Sinon : « Saisir le nom du dossier partagé » › `PARTAGE TV`.
- Vérifier d'abord que la version installée est la bonne (Toolkit Installer › Mettre à jour) : le message « ce PC ne partage aucun dossier » n'existe plus.
- Si Toolkit demande quand même un compte : le compte Windows du PC (voir le 1) marche toujours. Sinon, à noter pour Claude : le message affiché.
- **Sans le mot de passe Microsoft** (plan B, sur le PC, il suffit d'être sur la session habituelle et de cliquer « Oui ») :
  - **B1, le plus simple :** clic droit sur Démarrer › « Terminal (admin) », puis taper `Set-SmbServerConfiguration -RequireSecuritySignature $false -Force` et Entrée. Relancer Vidéos PC sur la TV : l'accès sans compte doit passer. Pour annuler : la même commande avec `$true`.
  - **B2 :** créer un compte local juste pour la TV : Paramètres › Comptes › Autres utilisateurs › Ajouter un compte › « Je ne dispose pas des informations de connexion de cette personne » › « Ajouter un utilisateur sans compte Microsoft ». Nom `tv`, un mot de passe simple. Dans Toolkit : « Se connecter avec un compte Windows », identifiant `tv`.

## 1. À avoir sous la main
- Rien si le dossier est partagé « ouvert » sur le réseau : Toolkit essaie d'abord **sans compte**, comme les autres applis.
- Sinon (le PC refuse l'accès sans compte), **l'identifiant et le mot de passe Windows du PC** qui partage les vidéos :
  - compte Microsoft : son adresse e-mail et son mot de passe (**pas** le code PIN) ;
  - compte local : son nom et son mot de passe.
- Astuce : si VLC lit déjà le dossier, ces infos y ont été tapées une fois, c'est les mêmes.
- Le PC doit être **allumé** (pas en veille) et sur le même Wi-Fi que la TV.

## 2. Mettre à jour
- Ouvrir **Toolkit Installer** › « Mettre à jour Toolkit ».

## 3. Premier lancement
1. Ouvrir la tuile **Vidéos PC**. Elle est à la fin de la grille : appui long sur OK › Déplacer, pour la ranger où tu veux.
2. Choisir le PC dans la liste. S'il n'y est pas : « Saisir l'adresse du PC » (voir le 6).
3. Toolkit essaie sans compte. Si le PC refuse, il demande l'identifiant et le mot de passe, puis **Se connecter**.
4. Choisir le dossier partagé. C'est fait une fois pour toutes : la tuile rouvre ensuite le dernier dossier.

## 4. La télécommande dans le lecteur
- **OK** : pause / lecture (et affiche les commandes).
- **◀ / ▶** : −10 s / +30 s (on peut rester appuyé).
- **▲ / ▼** : affiche les commandes. On y trouve le bouton **sous-titres** et la **roue** (piste audio, vitesse).
- **Retour** : ferme les commandes, puis quitte. La position est gardée : la liste affiche « reprise à … ».
- Un fichier de sous-titres (.srt, .ass, .vtt) posé à côté de la vidéo avec le même début de nom est chargé et affiché tout seul.

## 5. Tests à faire
- [ ] un **MP4** qui marchait bien dans le lecteur de la TV
- [ ] un fichier qui **buguait dans VLC** (cubes de couleur, freeze)
- [ ] une vidéo avec **sous-titres** intégrés, et une avec un fichier .srt à côté
- [ ] avance / recul / pause, puis changer de sous-titres et de piste audio
- [ ] quitter au milieu puis relancer : ça doit reprendre au bon endroit
- [ ] une vidéo **4K**, s'il y en a

**À noter pour Claude** (une photo ou quelques mots suffisent) :
- le **message** affiché en haut à gauche s'il y en a un (il dit ce qui coince) ;
- pour un fichier qui pose problème : son **extension** et sa **taille** (affichées dans la liste) ;
- si ça saccade : dès le début, tout le temps, ou par moments ?
- si un fichier part dans VLC : le message qui s'affiche juste avant (il donne le format).

## 6. Si le PC n'apparaît pas ou refuse
- **« PC injoignable »** : le PC dort ou n'est pas sur le même réseau. Le réveiller et relancer « Chercher à nouveau ».
- **Pas dans la liste** : sur le PC, Paramètres Windows › Réseau et Internet › Wi-Fi (ou Ethernet) › le réseau doit être en **Privé** (sinon Windows se cache). Ou saisir son adresse IP, qu'on trouve sur la même page (« Adresse IPv4 », du genre 192.168.1.20).
- **« Le PC refuse cet identifiant ou ce mot de passe »** : vérifier l'e-mail du compte Microsoft et utiliser le mot de passe du compte, pas le code PIN.
- Changer de PC ou de dossier plus tard : en bas de la liste, « Changer de PC ou de dossier partagé ».

## 7. Si ça coupe quand même (Wi-Fi)
- Le lecteur garde jusqu'à 2 minutes d'avance en mémoire, mais un fichier très lourd (4K, « remux ») peut dépasser ce que le Wi-Fi apporte.
- Mieux : TV en **Wi-Fi 5 GHz** (réseau « 5G » de la box) ou en **câble Ethernet**.
- Pour comparer dans VLC : Paramètres › Avancé › **valeur du cache réseau** à 3000 ms ou plus. Les cubes de couleur dans VLC viennent souvent d'un cache trop court sur un Wi-Fi qui ralentit.
