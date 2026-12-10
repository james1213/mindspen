# Wdrożenie na VPS

Jeden serwer z Dockerem: **Caddy** (HTTPS z Let's Encrypt), **serwer Notatek** (Java) i **PostgreSQL 18**.
Pliki (załączniki) leżą na dysku VPS, kopie zapasowe idą szyfrowane przez **restic** poza VPS.

```
Internet ──443──► Caddy ──► /api/*  → server:8080 ──► db:5432
                         └► reszta  → strona (później aplikacja webowa)
```

Na zewnątrz otwarte są tylko porty 80 i 443. Serwer i baza są dostępne wyłącznie w sieci Dockera.

---

## 1. Co jest potrzebne

| Co | Przykład | Koszt (orientacyjnie) |
|---|---|---|
| VPS: 2 vCPU, 4 GB RAM, Ubuntu 24.04 | Hetzner CX22 | ok. 4–5 €/mies. |
| Domena (albo subdomena) | `notatki.twojadomena.pl` | od kilkunastu zł/rok |
| Miejsce na kopie zapasowe **poza VPS** | Hetzner Storage Box BX11 (SFTP) albo Backblaze B2 | ok. 4 €/mies. / grosze |

W DNS domeny ustaw rekord **A** (i **AAAA**, jeśli VPS ma IPv6) wskazujący na adres VPS.
Zrób to na początku — rozchodzenie się zmian DNS może chwilę potrwać, a bez tego Caddy nie dostanie certyfikatu.

## 2. Przygotowanie VPS (jednorazowo)

Zaloguj się jako `root` (adres i hasło/klucz od dostawcy) i wykonaj:

```bash
# Użytkownik do pracy (zamiast roota) z Twoim kluczem SSH
adduser notatki
usermod -aG sudo notatki
mkdir -p /home/notatki/.ssh && cp ~/.ssh/authorized_keys /home/notatki/.ssh/
chown -R notatki:notatki /home/notatki/.ssh && chmod 700 /home/notatki/.ssh

# Logowanie tylko kluczem, bez roota
cat > /etc/ssh/sshd_config.d/notatki.conf <<'EOF'
PasswordAuthentication no
PermitRootLogin no
EOF
systemctl reload ssh

# Zapora: SSH, HTTP, HTTPS (443/udp = HTTP/3)
ufw allow OpenSSH && ufw allow 80/tcp && ufw allow 443/tcp && ufw allow 443/udp && ufw --force enable

# Automatyczne poprawki bezpieczeństwa systemu
apt-get update && apt-get install -y unattended-upgrades restic rsync git jq
```

> Zanim się wylogujesz, sprawdź w **drugim** oknie terminala, że `ssh notatki@ADRES_VPS` działa.

Dalej jako `notatki`. Docker z oficjalnego repozytorium:

```bash
sudo apt-get install -y ca-certificates curl
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" | sudo tee /etc/apt/sources.list.d/docker.list > /dev/null
sudo apt-get update
sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo usermod -aG docker notatki   # wyloguj się i zaloguj ponownie, żeby zadziałało
```

## 3. Kod na serwerze

**Opcja A (zalecana): prywatne repozytorium na GitHubie.** Na komputerze:

```powershell
git remote add origin git@github.com:TWOJ_LOGIN/notatki.git
```
```powershell
git push -u origin main
```

Na VPS dodaj klucz tylko do odczytu („Deploy key” w ustawieniach repozytorium):

```bash
ssh-keygen -t ed25519 -f ~/.ssh/github_notatki -N ""
cat ~/.ssh/github_notatki.pub    # wklej jako Deploy key (bez prawa zapisu)
printf 'Host github.com\n  IdentityFile ~/.ssh/github_notatki\n' >> ~/.ssh/config
git clone git@github.com:TWOJ_LOGIN/notatki.git ~/notatki
```

**Opcja B: bez GitHuba.** Na komputerze utwórz paczkę i wyślij ją na VPS:

```powershell
git bundle create notatki.bundle --all
```
```powershell
scp notatki.bundle notatki@ADRES_VPS:~
```

Na VPS: `git clone ~/notatki.bundle ~/notatki`. Przy aktualizacjach wysyłasz nową paczkę i robisz
`git -C ~/notatki pull ~/notatki.bundle main`.

## 4. Konfiguracja

```bash
cd ~/notatki/deploy
cp .env.example .env && chmod 600 .env
openssl rand -hex 24        # → POSTGRES_PASSWORD
openssl rand -base64 32     # → JWT_SECRET
openssl rand -base64 32     # → RESTIC_PASSWORD (zapisz też poza VPS, np. w menedżerze haseł!)
nano .env                   # uzupełnij DOMAIN, ACME_EMAIL, hasła, ADMIN_EMAIL, ADMIN_PASSWORD
sudo mkdir -p data/blobs && sudo chown 10001:10001 data/blobs   # katalog plików dla serwera
```

## 5. Uruchomienie

```bash
docker compose up -d --build      # pierwsze budowanie trwa kilka minut
docker compose logs -f server     # czekaj na „Started NotatkiApplication” i „Utworzono konto administratora”
curl https://TWOJA_DOMENA/api/v1/health    # → {"status":"ok",…}
```

Po pierwszym starcie **usuń `ADMIN_PASSWORD` z `.env`** — konto już istnieje, a hasło nie powinno leżeć na dysku.

Strona `https://TWOJA_DOMENA` pokazuje na razie informację o serwerze (aplikacja webowa będzie tam później).

## 6. Telefon

Najprościej: zbuduj wersję release z adresem serwera i własnym podpisem. Na komputerze, jednorazowo:

```powershell
keytool -genkeypair -v -keystore $HOME\notatki-release.jks -alias notatki -keyalg RSA -keysize 4096 -validity 10000
```

Dopisz do `%USERPROFILE%\.gradle\gradle.properties` (poza repozytorium; plik `.jks` i hasła przechowuj bezpiecznie —
bez nich nie zaktualizujesz aplikacji na telefonach):

```properties
notatki.serverUrl=https://TWOJA_DOMENA
notatki.keystore=C:/Users/TWOJ_UZYTKOWNIK/notatki-release.jks
notatki.keystorePassword=...
notatki.keyAlias=notatki
notatki.keyPassword=...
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

Rodzina: jako administrator utwórz zaproszenie (na razie przez API — w aplikacji pojawi się w kolejnej wersji):

```bash
TOKEN=$(curl -s https://TWOJA_DOMENA/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"TWOJ_EMAIL","password":"TWOJE_HASLO","client":"desktop","deviceName":"terminal"}' | jq -r .accessToken)
curl -s https://TWOJA_DOMENA/api/v1/invites -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{}' | jq -r .url
```

Wyślij link; w aplikacji „Mam zaproszenie” → wklej link → imię, e-mail, hasło.

## 7. Kopie zapasowe

Kopia = zrzut bazy (`pg_dump`) + katalog plików, szyfrowane przez restic, przechowywane poza VPS.

**Hetzner Storage Box (SFTP)** — klucz SSH dla kopii:

```bash
ssh-keygen -t ed25519 -f ~/.ssh/storagebox -N ""
cat ~/.ssh/storagebox.pub | ssh -p23 uXXXXXX@uXXXXXX.your-storagebox.de install-ssh-key
printf 'Host uXXXXXX.your-storagebox.de\n  Port 23\n  IdentityFile ~/.ssh/storagebox\n' >> ~/.ssh/config
```

W `.env`: `RESTIC_REPOSITORY=sftp:uXXXXXX@uXXXXXX.your-storagebox.de:notatki`. Potem:

```bash
cd ~/notatki/deploy
set -a; source <(grep -E '^RESTIC_' .env); set +a
restic init                       # jednorazowo
./backup.sh                       # pierwsza kopia — sprawdź, że kończy się „kopia zapasowa OK”
restic snapshots
```

Codziennie o 2:30 (przed nocnym sprzątaniem serwera o 3:30):

```bash
(crontab -l 2>/dev/null; echo "30 2 * * * $HOME/notatki/deploy/backup.sh >> $HOME/backup.log 2>&1") | crontab -
```

Przechowywane są kopie z 7 dni, 5 tygodni i 12 miesięcy. Opcjonalnie ustaw `BACKUP_PING_URL`
(np. darmowe [healthchecks.io](https://healthchecks.io)) — dostaniesz e-mail, gdy kopia się nie wykona.

**Przywracanie** (sprawdź raz na jakiś czas, że działa!):

```bash
cd ~/notatki/deploy && ./restore.sh            # najnowsza kopia; ./restore.sh <id> — wybrana
```

## 8. Aktualizacje

```bash
cd ~/notatki/deploy && ./update.sh     # git pull + przebudowa + restart (migracje bazy wykonują się same)
```

System aktualizuje się sam (`unattended-upgrades`); obrazy PostgreSQL i Caddy odświeżysz przez
`docker compose pull && docker compose up -d`.

## 9. Monitorowanie i problemy

- **Czy działa:** ustaw darmowe sprawdzanie adresu `https://TWOJA_DOMENA/api/v1/health` (np. UptimeRobot).
- **Logi:** `docker compose logs -f server` (albo `caddy`, `db`).
- **Brak certyfikatu HTTPS:** sprawdź, że domena wskazuje na VPS (`dig +short TWOJA_DOMENA`) i że porty 80/443 są otwarte.
- **Stan kontenerów:** `docker compose ps`; zużycie pamięci: `docker stats`.

## Co jest zabezpieczone

- Tylko HTTPS (certyfikat odnawiany automatycznie, HSTS); serwer aplikacji i baza niedostępne z internetu.
- Serwer działa w kontenerze jako zwykły użytkownik (nie root), z limitem pamięci.
- Sekrety tylko w `.env` (uprawnienia 600, poza gitem); logowanie SSH tylko kluczem.
- Kopie zapasowe szyfrowane po stronie VPS — dostawca miejsca na kopie nie widzi treści.
