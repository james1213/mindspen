# Wdrożenie na VPS (z istniejącym nginx i certbotem)

W Dockerze działają **serwer Mind's Pen** (Java) i **PostgreSQL 18**. HTTPS i ruch z internetu obsługuje
**Twój nginx** z certyfikatem od **certbota**. Pliki (załączniki) leżą na dysku VPS, kopie zapasowe idą
szyfrowane przez **restic** poza VPS.

```
Internet ──443──► nginx (certbot) ──► /api/*  → 127.0.0.1:8081 (serwer w Dockerze) ──► db (sieć Dockera)
                                  └► reszta  → /var/www/mindspen (aplikacja webowa z web/)
```

Serwer nasłuchuje tylko na `127.0.0.1`, a baza wyłącznie w sieci Dockera — z internetu nie da się do nich
dostać z pominięciem nginx. Inne strony na Twoim nginx nie są ruszane.

---

## 1. Co jest potrzebne

- VPS z nginx i certbotem (masz) oraz ok. **1,5 GB wolnej pamięci RAM** (serwer do 1 GB + baza).
- **Domena `mindspen.com` wskazująca na VPS.** W panelu DNS u rejestratora ustaw (najlepiej na samym początku,
  bo certbot potrzebuje działającego DNS):

  | Typ | Nazwa (host) | Wartość |
  |---|---|---|
  | A | `@` (czyli `mindspen.com`) | adres IPv4 VPS |
  | A | `www` | adres IPv4 VPS |
  | AAAA | `@` i `www` | adres IPv6 VPS — tylko jeśli VPS ma IPv6 i nginx na nim nasłuchuje |

  Usuń inne rekordy A/AAAA/CNAME dla `@` i `www`, które rejestrator mógł dodać domyślnie (np. stronę „parking”).
  Rekordów MX i TXT nie ruszaj. Swój adres IPv4 sprawdzisz na VPS poleceniem `curl -4 ifconfig.me`.
  Sprawdzenie DNS na komputerze (PowerShell): `Resolve-DnsName mindspen.com` i `Resolve-DnsName www.mindspen.com`
  — oba mają pokazać adres VPS (zwykle po kilku minutach, czasem do kilku godzin).
- **Miejsce na kopie zapasowe poza VPS**, np. Dysk Google, Hetzner Storage Box (SFTP) albo Backblaze B2.

## 2. Przygotowanie VPS (jednorazowo)

Instrukcja zakłada **Debian 12 „bookworm”** (jądro 6.1) albo nowszy. Sprawdź wersję systemu
(`uname -r` pokazuje tylko wersję jądra, np. `6.1.0-…`, a nie Debiana):

```bash
grep -E '^(PRETTY_NAME|VERSION_CODENAME)=' /etc/os-release   # oczekiwane: Debian GNU/Linux 12 (bookworm) lub 13 (trixie)
```

Sprawdź, czy jest Docker z Compose **w wersji 2** (polecenie `docker compose` ze spacją):

```bash
docker compose version     # np. „Docker Compose version v2.x”
```

Jeśli go nie ma albo masz tylko stary `docker-compose` (wersja 1 z pakietu Debiana — nie obsługuje tego pliku),
zainstaluj Dockera z oficjalnego repozytorium Debiana:

```bash
sudo apt-get update
sudo apt-get install -y ca-certificates curl
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/debian/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/debian $(. /etc/os-release && echo "$VERSION_CODENAME") stable" | sudo tee /etc/apt/sources.list.d/docker.list > /dev/null
sudo apt-get update
sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo usermod -aG docker $USER     # wyloguj się i zaloguj ponownie, żeby zadziałało
```

> Jeśli wcześniej był zainstalowany Docker z pakietów Debiana (`docker.io`, `docker-compose`), najpierw je usuń:
> `sudo apt-get remove docker.io docker-compose docker-doc podman-docker containerd runc`
> (kontenery i dane w `/var/lib/docker` zostają — sprawdź jednak, czy na VPS nie działa już coś w Dockerze).

Narzędzia do kopii zapasowych i skryptów:

```bash
sudo apt-get install -y restic rclone rsync cron git jq curl dnsutils
```

Porty 80 i 443 masz już otwarte dla nginx — nic więcej nie trzeba otwierać.

## 3. Kod na serwerze

**Opcja A (zalecana): prywatne repozytorium na GitHubie.** `TWOJ_LOGIN` poniżej to Twój login na GitHubie.

**Na komputerze (jednorazowo):**

1. Na GitHubie załóż **puste, prywatne** repozytorium `mindspen` („New repository”, **Private**, bez README,
   `.gitignore` i licencji).
2. Wyślij kod przez HTTPS — przy pierwszym razie Git Credential Manager (instalowany razem z Git for Windows)
   otworzy okno logowania GitHuba; klucz SSH na komputerze nie jest potrzebny:

```powershell
git remote add origin https://github.com/TWOJ_LOGIN/mindspen.git
```
```powershell
git push -u origin main
```

> `remote: Repository not found` oznacza, że repozytorium jeszcze nie istnieje albo nie jesteś zalogowany
> (dla prywatnego repozytorium GitHub odpowiada wtedy „nie ma takiego”). Jeśli `origin` był już ustawiony na adres
> `git@github.com:…`, zmień go: `git remote set-url origin https://github.com/TWOJ_LOGIN/mindspen.git`.

**Na VPS: klucz tylko do odczytu („Deploy key”).** Klucz dodaje się **do repozytorium, nie do konta** — VPS może
wtedy tylko pobierać ten jeden projekt; nawet ktoś, kto przejmie serwer, nie zmieni kodu ani nie zobaczy innych
Twoich repozytoriów.

1. Wygeneruj klucz i wyświetl jego **publiczną** część (plik `.pub` — tylko ją wolno kopiować):

```bash
ssh-keygen -t ed25519 -f ~/.ssh/github_mindspen -N "" -C "vps-mindspen"
cat ~/.ssh/github_mindspen.pub        # skopiuj całą linię „ssh-ed25519 …”
```

2. Na GitHubie: repozytorium `mindspen` → **Settings** (zakładka repozytorium, nie konta) → **Deploy keys** →
   **Add deploy key** → *Title*: np. `VPS`, *Key*: wklejona linia, **Allow write access — zostaw odznaczone** →
   **Add key**.

3. Powiedz SSH, którego klucza używać dla GitHuba. Łączymy się przez **port 443** (`ssh.github.com`) zamiast
   zwykłego 22 — wielu dostawców VPS blokuje wychodzące połączenia na port 22 (objaw:
   `ssh: connect to host github.com port 22: Connection timed out`), a 443 działa zawsze:

```bash
printf 'Host github.com\n  HostName ssh.github.com\n  Port 443\n  User git\n  IdentityFile ~/.ssh/github_mindspen\n  IdentitiesOnly yes\n' >> ~/.ssh/config
chmod 600 ~/.ssh/config
ssh -T git@github.com     # przy pierwszym połączeniu potwierdź odcisk serwera: yes
```

Poprawna odpowiedź: `Hi TWOJ_LOGIN/mindspen! You've successfully authenticated, but GitHub does not provide shell
access.` — nazwa repozytorium (a nie samego konta) potwierdza, że działa właśnie klucz wdrożeniowy.

4. Pobierz kod:

```bash
git clone git@github.com:TWOJ_LOGIN/mindspen.git ~/mindspen
```

> **Czym jest `git@github.com`?** To zwykły adres SSH w postaci `użytkownik@serwer`: wszyscy łączą się z GitHubem
> jako wspólny użytkownik `git`, a GitHub rozpoznaje, kto się łączy, po kluczu. Dzięki wpisowi w `~/.ssh/config`
> adres `github.com` prowadzi w rzeczywistości do `ssh.github.com` na port 443 z kluczem `github_mindspen`, więc
> polecenia `git clone`/`git pull` (także w `update.sh`) nie wymagają żadnych zmian.

**Gdy coś nie działa:**

- `Permission denied (publickey)` — klucz nie jest dodany do *tego* repozytorium albo w `~/.ssh/config` jest
  literówka w ścieżce. Szczegóły: `ssh -vT git@github.com` (szukaj linii z `github_mindspen`).
- `Connection timed out` także na porcie 443 — VPS nie wychodzi do internetu albo blokuje go lokalny firewall;
  sprawdź `curl -sI https://github.com | head -1`, `ufw status` i `iptables -S OUTPUT`.
- `Key is already in use` przy dodawaniu na GitHubie — ten sam klucz jest już podpięty gdzie indziej (np. do konta
  albo innego repozytorium); każdy deploy key musi być osobny — wygeneruj nowy pod inną nazwą pliku.
- W `~/.ssh/config` był już wpis `Host github.com` (np. dla innego projektu) — zamiast drugiego takiego wpisu
  użyj osobnego aliasu, np. `Host github-mindspen` (reszta jak wyżej), i klonuj przez
  `git clone git@github-mindspen:TWOJ_LOGIN/mindspen.git ~/mindspen`.

**Opcja B: bez GitHuba.** Na komputerze utwórz paczkę i wyślij ją na VPS:

```powershell
git bundle create mindspen.bundle --all
```
```powershell
scp mindspen.bundle UZYTKOWNIK@ADRES_VPS:~
```

Na VPS: `git clone ~/mindspen.bundle ~/mindspen`. Przy aktualizacjach wysyłasz nową paczkę i robisz
`git -C ~/mindspen pull ~/mindspen.bundle main`.

## 4. Konfiguracja

```bash
cd ~/mindspen/deploy
cp .env.example .env && chmod 600 .env
openssl rand -hex 24        # → POSTGRES_PASSWORD
openssl rand -base64 32     # → JWT_SECRET
openssl rand -base64 32     # → RESTIC_PASSWORD (zapisz też poza VPS, np. w menedżerze haseł!)
nano .env                   # uzupełnij hasła, ADMIN_EMAIL, ADMIN_PASSWORD (SERVER_PORT zmień, jeśli 8081 jest zajęty)
sudo mkdir -p data/blobs && sudo chown 10001:10001 data/blobs   # katalog plików dla serwera
```

Sprawdzenie, czy port jest wolny: `sudo ss -ltnp | grep 8081` (pusto = wolny).

## 5. Uruchomienie

```bash
docker compose up -d --build      # pierwsze budowanie trwa kilka minut
docker compose logs -f server     # czekaj na „Started MindsPenApplication” i „Utworzono konto administratora”
curl http://127.0.0.1:8081/api/v1/health   # → {"status":"ok",…}  (port z SERVER_PORT)
```

Po pierwszym starcie **usuń `ADMIN_PASSWORD` z `.env`** — konto już istnieje, a hasło nie powinno leżeć na dysku.

Pocztę (zaproszenia mailem, „Nie pamiętam hasła”) włączysz według rozdziału 11 — teraz albo później.

## 6. nginx i certyfikat

Aplikacja webowa — katalog należy do Ciebie, więc `update.sh` odświeży go bez `sudo`. Budowanie odbywa się
w kontenerze Node (obraz `node:22-alpine`), więc nie trzeba instalować Node na VPS; pierwsze trwa 1–2 minuty:

```bash
sudo mkdir -p /var/www/mindspen && sudo chown $USER /var/www/mindspen
cd ~/mindspen/deploy && ./build-web.sh
```

Konfiguracja nginx z [nginx/mindspen.conf](nginx/mindspen.conf) — `mindspen.com` obsługuje API i stronę,
a `www.mindspen.com` przekierowuje na `mindspen.com`. Jeśli zmieniłeś `SERVER_PORT`, popraw port w bloku `upstream`.

```bash
cd ~/mindspen/deploy
sudo cp nginx/mindspen.conf /etc/nginx/sites-available/mindspen
sudo ln -s /etc/nginx/sites-available/mindspen /etc/nginx/sites-enabled/mindspen
sudo nginx -t && sudo systemctl reload nginx     # nginx -t sprawdza konfigurację, zanim cokolwiek się zmieni
sudo certbot --nginx -d mindspen.com -d www.mindspen.com   # certyfikat + przekierowanie HTTP → HTTPS
curl https://mindspen.com/api/v1/health          # → {"status":"ok",…}
curl -sI https://www.mindspen.com | head -3      # → 301 i „location: https://mindspen.com/”
```

> Jeśli `certbot --nginx` zgłasza brak wtyczki nginx, doinstaluj ją: `sudo apt-get install -y python3-certbot-nginx`.
> Jeśli Twój nginx trzyma strony w `/etc/nginx/conf.d/` zamiast `sites-available`, zapisz plik jako
> `/etc/nginx/conf.d/mindspen.conf` i pomiń `ln -s`. Certbot sam odnawia certyfikat (timer systemowy
> `certbot.timer` — sprawdzisz go poleceniem `systemctl list-timers | grep certbot`).

Co ustawia ta konfiguracja: przekazywanie `/api/*` do serwera, WebSocket dla powiadomień (połączenia do 1 h),
pliki do 110 MB przesyłane strumieniowo, prawdziwy adres klienta dla limitu prób logowania
(nadpisywany, więc nie da się go podrobić), nagłówki bezpieczeństwa (HSTS, nosniff).

Pod `https://mindspen.com` działa teraz aplikacja webowa — zaloguj się kontem administratora. W Chrome i Edge
można ją zainstalować jak zwykły program (ikona „Zainstaluj” w pasku adresu), a na Androidzie — „Dodaj do ekranu
głównego”; wtedy pojawia się też w menu „Udostępnij”. Konfiguracja nginx ustawia dla niej nagłówki bezpieczeństwa
(m.in. Content-Security-Policy) i pamięć podręczną: pliki z `/assets/` na rok, `index.html` i service worker
zawsze świeże, więc nowa wersja dociera przy następnym otwarciu.

## 7. Telefon

Zbuduj wersję release z własnym podpisem (adres `https://mindspen.com` jest już wpisany jako domyślny
na ekranie logowania). Na komputerze, jednorazowo — **jedna z dwóch możliwości**:

**a) Nowy plik z kluczem:**

```powershell
keytool -genkeypair -v -keystore $HOME\mindspen-release.jks -alias mindspen -keyalg RSA -keysize 4096 -validity 10000
```

**b) Istniejący plik keystore innej Twojej aplikacji** (np. `keystore.jks` z innego projektu). Jeden plik może
przechowywać wiele kluczy pod różnymi nazwami (aliasami) — dodaj do niego **osobny klucz** dla Mind's Pen;
`keytool` zapyta o dotychczasowe hasło pliku, a klucze innych aplikacji zostaną nietknięte:

```powershell
keytool -genkeypair -v -keystore C:\sciezka\do\keystore.jks -alias mindspen -keyalg RSA -keysize 4096 -validity 10000
```
```powershell
keytool -list -keystore C:\sciezka\do\keystore.jks
```

Wtedy w `mindspen.keystore` poniżej wpisz ścieżkę do tego pliku, a w `mindspen.keystorePassword` — jego hasło.
Osobny klucz zamiast podpisywania obu aplikacji tym samym: wyciek albo przekazanie jednej aplikacji komuś innemu
nie dotyka drugiej, a Android nie traktuje ich jako „tego samego autora” (wspólne uprawnienia i dane).
Użycie dokładnie tego samego klucza (tego samego aliasu) też zadziała — Android i Google Play na to pozwalają — ale
nie jest zalecane. Zaleta wariantu b): jeden plik i jedno hasło pliku do zabezpieczenia.

> **Klucza nie da się później zmienić.** Aktualizacja instaluje się na telefonie tylko z tym samym podpisem
> (przy instalacji z pliku APK nie ma mechanizmu wymiany klucza; Google Play ma), więc wybierz wariant przed
> pierwszą instalacją wersji release. Wersje debug są podpisywane automatycznym kluczem deweloperskim i tej
> decyzji nie przesądzają. Kopia pliku `.jks` i haseł poza komputerem chroni **wszystkie** aplikacje
> podpisane kluczami z tego pliku.

Dopisz do `%USERPROFILE%\.gradle\gradle.properties` (poza repozytorium; plik `.jks` i hasła przechowuj bezpiecznie —
bez nich nie zaktualizujesz aplikacji na telefonach):

```properties
mindspen.keystore=C:/Users/TWOJ_UZYTKOWNIK/mindspen-release.jks
mindspen.keystorePassword=...
mindspen.keyAlias=mindspen
mindspen.keyPassword=...
```

Zbuduj i zainstaluj (telefon podłączony kablem, debugowanie USB włączone):

```powershell
cd android; ./gradlew :app:assembleRelease
```
```powershell
adb install app/build/outputs/apk/release/app-release.apk
```

Plik APK możesz też wysłać rodzinie (wymaga zgody na instalację z nieznanych źródeł). Wygodniejsza droga na później:
ścieżka **testów wewnętrznych w Google Play** (`./gradlew :app:bundleRelease`) — automatyczne aktualizacje.

Rodzina: jako administrator utwórz zaproszenie w aplikacji — na komputerze **menu konta (imię na dole listy) →
Zaproszenia**, na telefonie **☰ → Zaproszenia**. Z włączoną pocztą (rozdział 11) wystarczy wpisać adres, bez niej
wyślij link samodzielnie. Potem możesz udostępnić tej osobie notatnik
(⋮ / „…” przy notatniku → Udostępnij). To samo przez API, np. z terminala:

```bash
TOKEN=$(curl -s https://mindspen.com/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"TWOJ_EMAIL","password":"TWOJE_HASLO","client":"desktop","deviceName":"terminal"}' | jq -r .accessToken)
curl -s https://mindspen.com/api/v1/invites -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{}' | jq -r .url
```

Wyślij link; w aplikacji „Mam zaproszenie” → wklej link → imię, e-mail, hasło.

## 8. Kopie zapasowe

Kopia = zrzut bazy (`pg_dump`) + katalog plików, szyfrowane przez restic, przechowywane poza VPS.

Najpierw wybierz miejsce na kopie (8.1 **albo** 8.2), potem wykonaj 8.3.

### 8.1. Dysk Google

restic łączy się z Dyskiem przez [rclone](https://rclone.org/drive/). Polecenia wykonuj na VPS jako ten sam
użytkownik, z którego crona będą uruchamiane kopie (konfiguracja rclone leży w jego `~/.config/rclone/`).

**1. Własny identyfikator Google** (wspólny identyfikator rclone jest wycofywany w 2026 roku). Na
[console.cloud.google.com](https://console.cloud.google.com/projectcreate):

1. Utwórz osobny projekt, np. `mindspen-backup`, i wybierz go na górze strony.
2. Włącz [Google Drive API](https://console.cloud.google.com/apis/library/drive.googleapis.com).
3. **Ekran zgody OAuth → Rozpocznij**: nazwa, Twój e-mail, odbiorcy **Zewnętrzni** (External).
4. **Klienty → Utwórz klienta → Aplikacja komputerowa** (Desktop app). Zapisz identyfikator (kończy się na
   `.apps.googleusercontent.com`) i tajny klucz.
5. **Odbiorcy → Opublikuj aplikację** — stan ma być „W wersji produkcyjnej”. W trybie „Testowanie” dostęp wygasa po
   7 dniach i kopie przestają się robić. Gdy przycisk jest nieaktywny, uzupełnij stronę główną i politykę
   prywatności w **Elementy marki** (Branding). Weryfikacji aplikacji nie trzeba zgłaszać.

**2. Tunel SSH na czas logowania.** Google odsyła przeglądarkę pod adres `127.0.0.1:53682`, a tam na Twoim komputerze
nic nie słucha — rclone działa na VPS. Połącz się więc z VPS **ze swojego komputera** jednym z poleceń:

```powershell
ssh -L localhost:53682:localhost:53682 root@ADRES_VPS
```
```powershell
& "C:\Program Files\PuTTY\putty.exe" -i "C:\sciezka\klucz.ppk" -L 53682:localhost:53682 root@ADRES_VPS
```

Drugie jest dla kluczy `.ppk` (PuTTY), których `ssh` nie obsługuje. W otwartym już PuTTY tunel dodasz w
**Change Settings → Connection → SSH → Tunnels** (Source port `53682`, Destination `localhost:53682`, **Add**, **Apply**).

**3. Połączenie z Dyskiem** — w oknie z tunelem. `> /dev/null` ukrywa token, który rclone wypisałby na ekran:

```bash
rclone config create gdrive drive client_id=IDENTYFIKATOR client_secret=TAJNY_KLUCZ scope=drive.file use_trash=false > /dev/null
```

Wyświetlony link `http://127.0.0.1:53682/auth?state=…` otwórz na swoim komputerze i zezwól na dostęp (przy ostrzeżeniu
o niezweryfikowanej aplikacji: **Zaawansowane → Otwórz**). Potem sprawdź:

```bash
rclone mkdir gdrive:mindspen-backup && rclone lsd gdrive:
```

`drive.file` daje dostęp tylko do plików utworzonych przez rclone, a nie do całego Dysku. Nie usuwaj później tej
aplikacji ani jej dostępu w ustawieniach konta Google — rclone straciłby dostęp do kopii.

**Zapisz poza VPS także identyfikator i tajny klucz klienta.** Na nowym serwerze trzeba powtórzyć punkty 2 i 3 z tymi
samymi danymi — z innym identyfikatorem rclone nie zobaczy starych plików. Bez nich zostaje pobranie folderu
`mindspen-backup` przez stronę Dysku i ustawienie `RESTIC_REPOSITORY` na ścieżkę do niego.

| Problem | Rozwiązanie |
|---|---|
| `Błąd 401: invalid_client` | zły identyfikator: `rclone config show gdrive \| grep client_id`, potem `rclone config delete gdrive` i od nowa |
| `UNPROTECTED PRIVATE KEY FILE` | klucz mogą czytać inni użytkownicy: `icacls "sciezka\klucz" /inheritance:r /grant:r "${env:USERNAME}:F"` (PowerShell) |
| strona `127.0.0.1:53682` się nie otwiera | nie działa tunel z punktu 2 albo rclone został przerwany |

W `.env`: `RESTIC_REPOSITORY=rclone:gdrive:mindspen-backup`.

### 8.2. Hetzner Storage Box (SFTP)

Klucz SSH dla kopii:

```bash
ssh-keygen -t ed25519 -f ~/.ssh/storagebox -N ""
cat ~/.ssh/storagebox.pub | ssh -p23 uXXXXXX@uXXXXXX.your-storagebox.de install-ssh-key
printf 'Host uXXXXXX.your-storagebox.de\n  Port 23\n  IdentityFile ~/.ssh/storagebox\n' >> ~/.ssh/config
```

W `.env`: `RESTIC_REPOSITORY=sftp:uXXXXXX@uXXXXXX.your-storagebox.de:mindspen`.

### 8.3. Hasło, pierwsza kopia i cron

Hasło szyfrowania — wygeneruj, jeśli `RESTIC_PASSWORD` w `.env` jest puste, i **zapisz poza VPS** (np. w menedżerze
haseł). Bez niego kopii nie da się odczytać, a razem z serwerem zniknie też `.env`:

```bash
cd ~/mindspen/deploy
grep -q '^RESTIC_PASSWORD=.' .env || sed -i "s|^RESTIC_PASSWORD=.*|RESTIC_PASSWORD=$(openssl rand -hex 32)|" .env
grep '^RESTIC_' .env
```

Pierwsza kopia:

```bash
set -a; source <(grep -E '^RESTIC_' .env); set +a
restic init                       # jednorazowo
./backup.sh                       # pierwsza kopia — sprawdź, że kończy się „kopia zapasowa OK”
restic snapshots
```

Sprawdzenie, czy kopię da się odczytać (nie rusza działającej bazy) — powinna pojawić się lista zawartości:

```bash
restic restore latest --target /tmp/test-kopii
docker compose exec -T db pg_restore --list < "$(find /tmp/test-kopii -name mindspen.dump)" | head
rm -r /tmp/test-kopii
```

Codziennie o 2:30 czasu VPS (przed nocnym sprzątaniem serwera o 3:30):

```bash
(crontab -l 2>/dev/null; echo "30 2 * * * $HOME/mindspen/deploy/backup.sh >> $HOME/backup.log 2>&1") | crontab -
crontab -l                                                                # jedna linia z backup.sh
env -i HOME="$HOME" PATH=/usr/bin:/bin "$HOME/mindspen/deploy/backup.sh"  # próba w warunkach podobnych do crona
```

Następnego dnia: `tail -n 5 ~/backup.log`. Gdy brakuje polecenia `crontab`:
`sudo apt-get install -y cron && sudo systemctl enable --now cron`.

Przechowywane są kopie z 7 dni, 5 tygodni i 12 miesięcy; wysyłane są tylko nowe dane. Opcjonalnie ustaw
`BACKUP_PING_URL` (np. darmowe [healthchecks.io](https://healthchecks.io)) — dostaniesz e-mail, gdy kopia się nie wykona.
Pliki w miejscu kopii są zaszyfrowane i mają niezrozumiałe nazwy — nie usuwaj ich ani nie przenoś ręcznie.

**Zmiana hasła kopii** (istniejące kopie zostają):

```bash
cd ~/mindspen/deploy
set -a; source <(grep -E '^RESTIC_' .env); set +a       # obecne hasło
(umask 077; openssl rand -hex 32 > ~/restic-nowe.txt)
restic key passwd --new-password-file ~/restic-nowe.txt && sed -i "s|^RESTIC_PASSWORD=.*|RESTIC_PASSWORD=$(cat ~/restic-nowe.txt)|" .env
cat ~/restic-nowe.txt             # zapisz poza VPS, potem:  rm ~/restic-nowe.txt
```

### 8.4. Przywracanie

**Zastępuje obecną bazę i pliki** danymi z kopii. Sprawdź raz na jakiś czas, że działa (najlepiej na innym serwerze):

```bash
cd ~/mindspen/deploy
./backup.sh                 # obecny stan, na wypadek powrotu (pomiń, jeśli baza jest uszkodzona)
./restore.sh <id>           # wybrana kopia z listy `restic snapshots`; bez <id> — najnowsza
```

Urządzenia same pobiorą potem przywrócony stan od początku (niektóre mogą poprosić o zalogowanie). **Zmiany nowsze niż
kopia znikną także z nich** — jeśli są potrzebne, skopiuj je wcześniej poza aplikację na urządzeniu bez internetu.

**Pojedyncza notatka** (gdy nie ma jej w Koszu) — kopia wczytana do osobnej bazy, bez ruszania działającej:

```bash
set -a; source <(grep -E '^RESTIC_' .env); set +a
restic restore latest --target /tmp/kopia
docker compose exec db createdb -U mindspen mindspen_kopia
docker compose exec -T db pg_restore -U mindspen -d mindspen_kopia --no-owner < "$(find /tmp/kopia -name mindspen.dump)"
docker compose exec db psql -U mindspen -d mindspen_kopia -c \
  "SELECT note_id, data->>'text' FROM records WHERE entity = 'block' AND NOT deleted AND data->>'text' ILIKE '%szukane słowo%'"
docker compose exec db dropdb -U mindspen mindspen_kopia && rm -r /tmp/kopia      # na koniec
```

**Nowy serwer:** zainstaluj aplikację (rozdziały 2–6) z zapisanym poza VPS plikiem `.env`, połącz rclone z tym samym
identyfikatorem Google (8.1), zrób `./restore.sh`.

## 9. Aktualizacje

```bash
cd ~/mindspen/deploy && ./update.sh     # git pull + przebudowa serwera + aplikacja webowa (migracje bazy wykonują się same)
```

Obraz PostgreSQL odświeżysz przez `docker compose pull && docker compose up -d`.

## 10. Monitorowanie i problemy

- **Czy działa:** ustaw darmowe sprawdzanie adresu `https://mindspen.com/api/v1/health` (np. UptimeRobot).
- **Logi:** `docker compose logs -f server` (albo `db`); nginx: `sudo tail -f /var/log/nginx/error.log`.
- **502 Bad Gateway:** serwer jeszcze startuje albo port w nginx nie zgadza się z `SERVER_PORT` (`docker compose ps`).
- **Brak certyfikatu:** sprawdź, że domena wskazuje na VPS (`dig +short mindspen.com`).
- **Stan kontenerów:** `docker compose ps`; zużycie pamięci: `docker stats`.

## 11. Poczta (zaproszenia i hasła mailem)

Serwer wysyła przez zwykłą skrzynkę pocztową, tak jak program pocztowy. **Własnego serwera pocztowego na VPS nie instaluj:**
`mindspen.com` pozwala wysyłać tylko serwerom OVH (rekord SPF `include:mx.ovh.com -all`), więc wiadomości wysłane wprost
z VPS byłyby odrzucane albo trafiałyby do spamu.

**1. Skrzynka.** W panelu OVHcloud: **Web Cloud → Emails → MX Plan** → wybierz usługę → zakładka **Konto e-mail** →
**Dodaj konto**. Adres np. `no-reply@mindspen.com` i długie, losowe hasło. Jeśli na liście nie ma usługi dla
`mindspen.com`, trzeba ją najpierw zamówić albo włączyć — OVH dołącza skrzynkę do części ofert domen i hostingu.

**2. Ustawienia.** W `~/mindspen/deploy/.env` dopisz (hasło w pojedynczych cudzysłowach):

```bash
SMTP_HOST=smtp.mail.ovh.net
SMTP_PORT=465
SMTP_USER=no-reply@mindspen.com
SMTP_PASSWORD='haslo-skrzynki'
```

**3. Uruchomienie i sprawdzenie:**

```bash
docker compose up -d server
docker compose logs server | grep Poczta     # → „Poczta: połączono z smtp.mail.ovh.net:465, nadawca no-reply@mindspen.com”
```

Potem wyślij z aplikacji zaproszenie na własny drugi adres (np. w Gmailu) i sprawdź, czy nie wpadło do spamu.

**4. DKIM** (podpis, dzięki któremu wiadomości rzadziej trafiają do spamu) OVH włącza zwykle sam. Sprawdzenie: **MX Plan →
Przegląd → Domena do skonfigurowania**, wskaźnik **DKIM**; czerwony kliknij i wybierz **Skonfiguruj DKIM**. Trwa to do 24 godzin.

Co się wtedy zmienia:

- Zaproszenia: administrator wpisuje adres i serwer wysyła link. Link z wiadomości od razu pozwala założyć konto.
- Link skopiowany ręcznie: zakładając konto, trzeba podać kod, który przyjdzie na wpisany adres.
- Logowanie: „Nie pamiętam hasła” wysyła link do nowego hasła na adres konta. **Sprawdź w Użytkownicy…, czy adresy obecnych
  kont są prawdziwe** (także administratora) — na nieistniejący adres link nie dotrze, a kto czyta pocztę pod adresem konta,
  ten może zmienić jego hasło.

**Problemy** (`docker compose logs server | grep Poczta`):

- `AuthenticationFailedException` — zły adres skrzynki albo hasło; użytkownik to pełny adres e-mail.
- `Connection timed out` / `Couldn't connect` — zły `SMTP_HOST` lub port albo zapora VPS blokuje ruch wychodzący:
  `nc -zv smtp.mail.ovh.net 465`.
- Błąd w ustawieniach poczty nie zatrzymuje serwera — notatki działają dalej, a hasło można zmienić linkiem od administratora.

**Inny dostawca** (Gmail z hasłem aplikacji, Brevo itp.): jego `SMTP_HOST`, `SMTP_USER`, `SMTP_PASSWORD`, zwykle `SMTP_PORT=587`.
Jeśli wysyłasz z adresu `@mindspen.com`, dodaj do DNS rekordy SPF i DKIM, które poda dostawca. Wyłączenie poczty: puste `SMTP_HOST`.

## Co jest zabezpieczone

- Tylko HTTPS przez nginx (certyfikat odnawiany przez certbota, HSTS); serwer nasłuchuje tylko na `127.0.0.1`,
  baza tylko w sieci Dockera.
- Serwer działa w kontenerze jako zwykły użytkownik (nie root), z limitem pamięci.
- Sekrety tylko w `.env` (uprawnienia 600, poza gitem).
- Kopie zapasowe szyfrowane po stronie VPS — dostawca miejsca na kopie nie widzi treści.
