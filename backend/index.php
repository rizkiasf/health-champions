<?php
// Health Champions - API backend PHP + SQLite (tahap 1)
// Semua respons JSON. Aksi dipilih lewat ?action=...
declare(strict_types=1);
header('Content-Type: application/json; charset=utf-8');
header('X-Content-Type-Options: nosniff');

$dataDir = __DIR__ . '/data';
if (!is_dir($dataDir)) { @mkdir($dataDir, 0775, true); }
$dbPath = $dataDir . '/health-champions.sqlite';
try {
    $db = new PDO('sqlite:' . $dbPath, null, null, [
        PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
        PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
    ]);
    $db->exec('PRAGMA journal_mode=WAL');
    $db->exec('PRAGMA foreign_keys=ON');
    $db->exec('PRAGMA busy_timeout=5000');
} catch (Throwable $e) {
    http_response_code(500);
    echo json_encode(['ok' => false, 'error' => 'Database tidak bisa dibuka. Periksa izin folder data.']);
    exit;
}

$db->exec("CREATE TABLE IF NOT EXISTS users(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    username TEXT NOT NULL UNIQUE,
    display_name TEXT NOT NULL,
    pass_hash TEXT NOT NULL,
    character TEXT NOT NULL DEFAULT 'dino',
    invite_code TEXT NOT NULL UNIQUE,
    created_at INTEGER NOT NULL)");
$db->exec("CREATE TABLE IF NOT EXISTS sessions(
    token_hash TEXT PRIMARY KEY,
    user_id INTEGER NOT NULL REFERENCES users(id),
    created_at INTEGER NOT NULL)");
$db->exec("CREATE TABLE IF NOT EXISTS friendships(
    user_id INTEGER NOT NULL REFERENCES users(id),
    friend_id INTEGER NOT NULL REFERENCES users(id),
    created_at INTEGER NOT NULL,
    PRIMARY KEY(user_id, friend_id))");
$db->exec("CREATE TABLE IF NOT EXISTS daily_steps(
    user_id INTEGER NOT NULL REFERENCES users(id),
    day TEXT NOT NULL,
    steps INTEGER NOT NULL,
    flagged INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL,
    PRIMARY KEY(user_id, day))");
$db->exec("CREATE TABLE IF NOT EXISTS reminders(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    from_id INTEGER NOT NULL REFERENCES users(id),
    to_id INTEGER NOT NULL REFERENCES users(id),
    message TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    seen INTEGER NOT NULL DEFAULT 0)");
$db->exec("CREATE TABLE IF NOT EXISTS messages(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    sender_id INTEGER NOT NULL REFERENCES users(id),
    receiver_id INTEGER NOT NULL REFERENCES users(id),
    kind TEXT NOT NULL,
    body TEXT NOT NULL DEFAULT '',
    photo_path TEXT NOT NULL DEFAULT '',
    sticker_id TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL,
    read_at INTEGER)");
$db->exec("CREATE INDEX IF NOT EXISTS idx_messages_pair ON messages(sender_id, receiver_id, id)");
$db->exec("CREATE INDEX IF NOT EXISTS idx_messages_receiver ON messages(receiver_id, id)");
$db->exec("CREATE TABLE IF NOT EXISTS fcm_tokens(
    user_id INTEGER NOT NULL REFERENCES users(id),
    token TEXT NOT NULL,
    updated_at INTEGER NOT NULL,
    PRIMARY KEY(user_id, token))");
$db->exec("CREATE TABLE IF NOT EXISTS login_attempts(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    username TEXT NOT NULL,
    ip TEXT NOT NULL,
    attempted_at INTEGER NOT NULL,
    success INTEGER NOT NULL DEFAULT 0)");

$db->exec("CREATE TABLE IF NOT EXISTS water_logs(
    user_id INTEGER NOT NULL REFERENCES users(id),
    day TEXT NOT NULL, glasses INTEGER NOT NULL, updated_at INTEGER NOT NULL,
    PRIMARY KEY(user_id, day))");
$db->exec("CREATE TABLE IF NOT EXISTS sleep_logs(
    user_id INTEGER NOT NULL REFERENCES users(id),
    day TEXT NOT NULL, minutes INTEGER NOT NULL,
    bed_time TEXT NOT NULL DEFAULT '', wake_time TEXT NOT NULL DEFAULT '',
    updated_at INTEGER NOT NULL, PRIMARY KEY(user_id, day))");
$db->exec("CREATE TABLE IF NOT EXISTS user_settings(
    user_id INTEGER PRIMARY KEY REFERENCES users(id),
    water_target INTEGER NOT NULL DEFAULT 8,
    sleep_target_minutes INTEGER NOT NULL DEFAULT 480,
    sleep_reminder_time TEXT NOT NULL DEFAULT '22:00')");
$db->exec("CREATE TABLE IF NOT EXISTS weekly_claims(
    user_id INTEGER NOT NULL REFERENCES users(id),
    week_start TEXT NOT NULL, points INTEGER NOT NULL, claimed_at INTEGER NOT NULL,
    PRIMARY KEY(user_id, week_start))");
$db->exec("CREATE TABLE IF NOT EXISTS user_badges(
    user_id INTEGER NOT NULL REFERENCES users(id),
    badge_id TEXT NOT NULL, earned_at INTEGER NOT NULL,
    PRIMARY KEY(user_id, badge_id))");

const CHARACTERS = ['dino', 'mimi', 'panda', 'rubi', 'pingu', 'koko'];
const STICKER_CHARACTERS = ['dino','mimi','panda','rubi','pingu','koko','momo','kala','nara','raka'];
const STICKER_EXPRESSIONS = ['senyum','tertawa','cinta','kaget','sedih','marah','ngantuk','kedip','jempol','merayakan','malu','lari','idle','jalan','juara','khawatir'];
const MAX_PHOTO_BYTES = 2097152;    // 2 MB setelah kompres aplikasi
const MAX_MESSAGES_PER_MIN = 30;
const MAX_DAILY_STEPS = 60000;      // batas harian wajar
const MAX_STEPS_PER_MIN = 250;      // manusia lari pun di bawah ini
const JUMP_BUFFER = 500;            // toleransi sinkron pertama/jarang
const MAX_DECREASE = 200;           // koreksi wajar dalam hari yang sama

function out(array $data, int $code = 200): void {
    http_response_code($code);
    echo json_encode($data, JSON_UNESCAPED_UNICODE);
    exit;
}
function body(): array {
    $raw = file_get_contents('php://input');
    $j = json_decode($raw ?: '', true);
    return is_array($j) ? $j : [];
}
function cleanName(string $s, int $max): string {
    return mb_substr(trim(preg_replace('/\s+/', ' ', $s)), 0, $max);
}
function validDay(string $d): bool {
    if (!preg_match('/^\d{4}-\d{2}-\d{2}$/', $d)) return false;
    $dt = DateTimeImmutable::createFromFormat('Y-m-d', $d);
    if (!$dt) return false;
    // tanggal tidak boleh lebih dari 1 hari di masa depan (beda zona waktu)
    return $d <= date('Y-m-d', time() + 86400) && $d >= date('Y-m-d', time() - 366 * 86400);
}
function makeInviteCode(PDO $db): string {
    $chars = 'ABCDEFGHJKMNPQRSTUVWXYZ23456789';
    for ($try = 0; $try < 20; $try++) {
        $code = '';
        for ($i = 0; $i < 6; $i++) $code .= $chars[random_int(0, strlen($chars) - 1)];
        $st = $db->prepare('SELECT 1 FROM users WHERE invite_code=?');
        $st->execute([$code]);
        if (!$st->fetch()) return $code;
    }
    throw new RuntimeException('gagal membuat kode undangan');
}
function newSession(PDO $db, int $userId): string {
    $token = bin2hex(random_bytes(32));
    $st = $db->prepare('INSERT INTO sessions(token_hash,user_id,created_at) VALUES(?,?,?)');
    $st->execute([hash('sha256', $token), $userId, time()]);
    return $token;
}
function authUser(PDO $db): array {
    $hdr = $_SERVER['HTTP_AUTHORIZATION'] ?? '';
    if (!preg_match('/^Bearer\s+(.+)$/', $hdr, $m)) out(['ok' => false, 'error' => 'Belum masuk.'], 401);
    $st = $db->prepare('SELECT u.* FROM sessions s JOIN users u ON u.id=s.user_id WHERE s.token_hash=?');
    $st->execute([hash('sha256', trim($m[1]))]);
    $u = $st->fetch();
    if (!$u) out(['ok' => false, 'error' => 'Sesi tidak berlaku, masuk lagi.'], 401);
    return $u;
}
function publicUser(array $u): array {
    return ['id' => (int)$u['id'], 'username' => $u['username'], 'name' => $u['display_name'],
            'character' => $u['character'], 'invite_code' => $u['invite_code']];
}
function friendIds(PDO $db, int $userId): array {
    $st = $db->prepare('SELECT friend_id FROM friendships WHERE user_id=?');
    $st->execute([$userId]);
    return array_map('intval', array_column($st->fetchAll(), 'friend_id'));
}

const WEEKLY_GOAL = 35000;   // tantangan mingguan: 35rb langkah = 100 poin
const WEEKLY_GOAL2 = 70000;  // 70rb langkah = 200 poin
function weekStartOf(string $day): string {
    $dt = new DateTimeImmutable($day);
    $dow = (int)$dt->format('N'); // 1 Senin .. 7 Minggu
    return $dt->modify('-' . ($dow - 1) . ' days')->format('Y-m-d');
}
function healthSettings(PDO $db, int $userId): array {
    $st = $db->prepare('SELECT water_target, sleep_target_minutes, sleep_reminder_time
        FROM user_settings WHERE user_id=?');
    $st->execute([$userId]);
    $r = $st->fetch();
    return ['water_target' => $r ? (int)$r['water_target'] : 8,
            'sleep_target_minutes' => $r ? (int)$r['sleep_target_minutes'] : 480,
            'sleep_reminder_time' => $r ? $r['sleep_reminder_time'] : '22:00'];
}
function saveHealthSettings(PDO $db, int $userId, array $patch): void {
    $cur = healthSettings($db, $userId);
    $cur = array_merge($cur, $patch);
    $st = $db->prepare('INSERT INTO user_settings(user_id,water_target,sleep_target_minutes,sleep_reminder_time)
        VALUES(?,?,?,?) ON CONFLICT(user_id) DO UPDATE SET
        water_target=excluded.water_target,
        sleep_target_minutes=excluded.sleep_target_minutes,
        sleep_reminder_time=excluded.sleep_reminder_time');
    $st->execute([$userId, $cur['water_target'], $cur['sleep_target_minutes'],
                  $cur['sleep_reminder_time']]);
}

function areFriends(PDO $db, int $a, int $b): bool {
    $st = $db->prepare('SELECT 1 FROM friendships WHERE user_id=? AND friend_id=?');
    $st->execute([$a, $b]);
    return (bool)$st->fetch();
}
function requireFriend(PDO $db, array $me, int $toId): void {
    if ($toId <= 0 || $toId === (int)$me['id'] || !areFriends($db, (int)$me['id'], $toId))
        out(['ok' => false, 'error' => 'Hanya bisa chat dengan teman yang sudah berteman.'], 403);
}
function checkMessageRate(PDO $db, int $userId): void {
    $st = $db->prepare('SELECT COUNT(*) c FROM messages WHERE sender_id=? AND created_at>?');
    $st->execute([$userId, time() - 60]);
    if ((int)$st->fetch()['c'] >= MAX_MESSAGES_PER_MIN)
        out(['ok' => false, 'error' => 'Terlalu cepat mengirim pesan. Tunggu sebentar.'], 429);
}
function messageRow(array $r): array {
    return ['id' => (int)$r['id'], 'sender_id' => (int)$r['sender_id'],
        'receiver_id' => (int)$r['receiver_id'], 'kind' => $r['kind'],
        'body' => $r['body'], 'photo_path' => $r['photo_path'],
        'sticker_id' => $r['sticker_id'], 'created_at' => (int)$r['created_at'],
        'read_at' => $r['read_at'] === null ? null : (int)$r['read_at']];
}
function insertMessage(PDO $db, int $from, int $to, string $kind, string $body,
                       string $photoPath, string $stickerId): array {
    $st = $db->prepare('INSERT INTO messages(sender_id,receiver_id,kind,body,photo_path,sticker_id,created_at)
        VALUES(?,?,?,?,?,?,?)');
    $st->execute([$from, $to, $kind, $body, $photoPath, $stickerId, time()]);
    $st = $db->prepare('SELECT * FROM messages WHERE id=?');
    $st->execute([(int)$db->lastInsertId()]);
    return messageRow($st->fetch());
}


// ---------- FCM push (v1.9) ----------
// Kunci service account TIDAK ikut paket; Mas/Michie menaruhnya langsung
// di data/firebase-service-account.json lewat file manager hosting.
// Bila file belum ada, push dilewati diam-diam dan polling tetap jalan.
const FCM_PROJECT_ID = 'health-champions';
function fcmServiceAccount(): ?array {
    $path = __DIR__ . '/data/firebase-service-account.json';
    if (!is_readable($path)) return null;
    $j = json_decode((string)@file_get_contents($path), true);
    if (!is_array($j) || empty($j['client_email']) || empty($j['private_key'])) return null;
    return $j;
}
function b64url(string $s): string {
    return rtrim(strtr(base64_encode($s), '+/', '-_'), '=');
}
function fcmJwt(array $sa, int $now): ?string {
    $header = b64url(json_encode(['alg' => 'RS256', 'typ' => 'JWT']));
    $claims = b64url(json_encode([
        'iss' => $sa['client_email'],
        'scope' => 'https://www.googleapis.com/auth/firebase.messaging',
        'aud' => 'https://oauth2.googleapis.com/token',
        'iat' => $now, 'exp' => $now + 3600,
    ]));
    $input = $header . '.' . $claims;
    $sig = '';
    if (!openssl_sign($input, $sig, $sa['private_key'], OPENSSL_ALGO_SHA256)) return null;
    return $input . '.' . b64url($sig);
}
function fcmAccessToken(array $sa): ?string {
    static $cached = null; static $cachedUntil = 0;
    if ($cached !== null && time() < $cachedUntil) return $cached;
    $jwt = fcmJwt($sa, time());
    if ($jwt === null) return null;
    $ctx = stream_context_create(['http' => [
        'method' => 'POST', 'timeout' => 10, 'ignore_errors' => true,
        'header' => "Content-Type: application/x-www-form-urlencoded\r\n",
        'content' => http_build_query([
            'grant_type' => 'urn:ietf:params:oauth:grant-type:jwt-bearer',
            'assertion' => $jwt]),
    ]]);
    $resp = @file_get_contents('https://oauth2.googleapis.com/token', false, $ctx);
    $j = json_decode($resp ?: '', true);
    if (empty($j['access_token'])) return null;
    $cached = $j['access_token'];
    $cachedUntil = time() + max(60, (int)($j['expires_in'] ?? 3600) - 120);
    return $cached;
}
function fcmPayload(string $token, array $data): array {
    // data-only agar aplikasi yang menampilkan notifikasi (dedupe ID sama
    // dengan polling); semua nilai data harus string
    $str = [];
    foreach ($data as $k => $v) $str[$k] = (string)$v;
    return ['message' => ['token' => $token, 'data' => $str,
        'android' => ['priority' => 'HIGH']]];
}
/** Kirim push ke semua perangkat pengguna; kegagalan tidak menggagalkan aksi. */
function fcmPush(PDO $db, int $toUserId, array $data): void {
    try {
        $sa = fcmServiceAccount();
        if ($sa === null) return; // kunci belum ditaruh: lewati diam-diam
        $st = $db->prepare('SELECT token FROM fcm_tokens WHERE user_id=?');
        $st->execute([$toUserId]);
        $tokens = array_column($st->fetchAll(), 'token');
        if (!$tokens) return;
        $access = fcmAccessToken($sa);
        if ($access === null) return;
        $project = $sa['project_id'] ?? FCM_PROJECT_ID;
        foreach ($tokens as $token) {
            $ctx = stream_context_create(['http' => [
                'method' => 'POST', 'timeout' => 10, 'ignore_errors' => true,
                'header' => "Content-Type: application/json\r\nAuthorization: Bearer $access\r\n",
                'content' => json_encode(fcmPayload($token, $data)),
            ]]);
            $resp = @file_get_contents(
                "https://fcm.googleapis.com/v1/projects/$project/messages:send", false, $ctx);
            $j = json_decode($resp ?: '', true);
            $status = $j['error']['status'] ?? '';
            $msg = $j['error']['message'] ?? '';
            if ($status === 'UNREGISTERED' || $status === 'INVALID_ARGUMENT'
                || stripos($msg, 'not a valid FCM') !== false
                || stripos($msg, 'registration token') !== false) {
                $del = $db->prepare('DELETE FROM fcm_tokens WHERE user_id=? AND token=?');
                $del->execute([$toUserId, $token]); // token mati dibersihkan
            }
        }
    } catch (Throwable $e) { /* push gagal tidak boleh menggagalkan chat/remind */ }
}
function chatPushData(array $me, array $message): array {
    $snippet = $message['kind'] === 'photo' ? 'Mengirim foto'
        : ($message['kind'] === 'sticker' ? 'Mengirim stiker'
        : mb_substr(trim($message['body']), 0, 80));
    return ['type' => 'chat', 'message_id' => $message['id'],
        'sender_id' => $me['id'], 'sender_name' => $me['display_name'],
        'sender_character' => $me['character'], 'kind' => $message['kind'],
        'snippet' => $snippet];
}

$action = $_GET['action'] ?? '';
$in = body();

try {
switch ($action) {

case 'ping':
    out(['ok' => true, 'app' => 'Health Champions', 'version' => 1]);

case 'register': {
    $username = strtolower(cleanName((string)($in['username'] ?? ''), 24));
    $name = cleanName((string)($in['name'] ?? ''), 40);
    $pass = (string)($in['password'] ?? '');
    $char = (string)($in['character'] ?? 'dino');
    if (!preg_match('/^[a-z0-9_.]{3,24}$/', $username))
        out(['ok' => false, 'error' => 'Nama pengguna 3-24 huruf kecil, angka, titik, atau garis bawah.'], 422);
    if ($name === '') $name = $username;
    if (strlen($pass) < 6) out(['ok' => false, 'error' => 'Kata sandi minimal 6 karakter.'], 422);
    if (!in_array($char, CHARACTERS, true)) $char = 'dino';
    $st = $db->prepare('SELECT 1 FROM users WHERE username=?');
    $st->execute([$username]);
    if ($st->fetch()) out(['ok' => false, 'error' => 'Nama pengguna sudah dipakai.'], 409);
    $code = makeInviteCode($db);
    $st = $db->prepare('INSERT INTO users(username,display_name,pass_hash,character,invite_code,created_at) VALUES(?,?,?,?,?,?)');
    $st->execute([$username, $name, password_hash($pass, PASSWORD_DEFAULT), $char, $code, time()]);
    $id = (int)$db->lastInsertId();
    $st = $db->prepare('SELECT * FROM users WHERE id=?'); $st->execute([$id]);
    out(['ok' => true, 'token' => newSession($db, $id), 'user' => publicUser($st->fetch())]);
}

case 'login': {
    $username = strtolower(cleanName((string)($in['username'] ?? ''), 24));
    $pass = (string)($in['password'] ?? '');
    $ip = $_SERVER['REMOTE_ADDR'] ?? 'unknown';
    // rate limit: 10 kegagalan / 10 menit per username+ip
    $st = $db->prepare('SELECT COUNT(*) c FROM login_attempts WHERE username=? AND ip=? AND success=0 AND attempted_at>?');
    $st->execute([$username, $ip, time() - 600]);
    if ((int)$st->fetch()['c'] >= 10)
        out(['ok' => false, 'error' => 'Terlalu banyak percobaan masuk. Coba lagi 10 menit lagi.'], 429);
    $st = $db->prepare('SELECT * FROM users WHERE username=?'); $st->execute([$username]);
    $u = $st->fetch();
    $ok = $u && password_verify($pass, $u['pass_hash']);
    $st = $db->prepare('INSERT INTO login_attempts(username,ip,attempted_at,success) VALUES(?,?,?,?)');
    $st->execute([$username, $ip, time(), $ok ? 1 : 0]);
    if (!$ok) out(['ok' => false, 'error' => 'Nama pengguna atau kata sandi salah.'], 401);
    out(['ok' => true, 'token' => newSession($db, (int)$u['id']), 'user' => publicUser($u)]);
}

case 'logout': {
    $me = authUser($db);
    $hdr = $_SERVER['HTTP_AUTHORIZATION'] ?? '';
    preg_match('/^Bearer\s+(.+)$/', $hdr, $m);
    $st = $db->prepare('DELETE FROM sessions WHERE token_hash=?');
    $st->execute([hash('sha256', trim($m[1] ?? ''))]);
    out(['ok' => true]);
}

case 'profile': {
    $me = authUser($db);
    $name = cleanName((string)($in['name'] ?? $me['display_name']), 40);
    $char = (string)($in['character'] ?? $me['character']);
    if ($name === '') $name = $me['display_name'];
    if (!in_array($char, CHARACTERS, true)) $char = $me['character'];
    $st = $db->prepare('UPDATE users SET display_name=?, character=? WHERE id=?');
    $st->execute([$name, $char, $me['id']]);
    $st = $db->prepare('SELECT * FROM users WHERE id=?'); $st->execute([$me['id']]);
    out(['ok' => true, 'user' => publicUser($st->fetch())]);
}

case 'add_friend': {
    $me = authUser($db);
    $code = strtoupper(cleanName((string)($in['invite_code'] ?? ''), 12));
    $st = $db->prepare('SELECT * FROM users WHERE invite_code=?'); $st->execute([$code]);
    $friend = $st->fetch();
    if (!$friend) out(['ok' => false, 'error' => 'Kode undangan tidak ditemukan.'], 404);
    if ((int)$friend['id'] === (int)$me['id']) out(['ok' => false, 'error' => 'Itu kode undanganmu sendiri.'], 422);
    $now = time();
    $st = $db->prepare('INSERT OR IGNORE INTO friendships(user_id,friend_id,created_at) VALUES(?,?,?)');
    $st->execute([$me['id'], $friend['id'], $now]);
    $st->execute([$friend['id'], $me['id'], $now]); // pertemanan dua arah
    out(['ok' => true, 'friend' => publicUser($friend)]);
}

case 'friends': {
    $me = authUser($db);
    $ids = friendIds($db, (int)$me['id']);
    $list = [];
    foreach ($ids as $fid) {
        $st = $db->prepare('SELECT * FROM users WHERE id=?'); $st->execute([$fid]);
        if ($u = $st->fetch()) $list[] = publicUser($u);
    }
    out(['ok' => true, 'friends' => $list, 'invite_code' => $me['invite_code']]);
}

case 'submit_steps': {
    $me = authUser($db);
    $day = (string)($in['day'] ?? date('Y-m-d'));
    $steps = $in['steps'] ?? null;
    if (!validDay($day)) out(['ok' => false, 'error' => 'Tanggal tidak valid.'], 422);
    if (!is_numeric($steps) || (int)$steps < 0) out(['ok' => false, 'error' => 'Langkah tidak valid.'], 422);
    $steps = (int)$steps;
    if ($steps > MAX_DAILY_STEPS)
        out(['ok' => false, 'error' => 'Langkah melebihi batas harian wajar (' . MAX_DAILY_STEPS . ').'], 422);
    $st = $db->prepare('SELECT steps, updated_at FROM daily_steps WHERE user_id=? AND day=?');
    $st->execute([$me['id'], $day]);
    $prev = $st->fetch();
    $flagged = 0;
    if ($prev) {
        $prevSteps = (int)$prev['steps'];
        if ($steps < $prevSteps - MAX_DECREASE)
            out(['ok' => false, 'error' => 'Langkah hari ini tidak boleh turun jauh dari catatan sebelumnya.'], 422);
        $elapsedMin = max(0, (time() - (int)$prev['updated_at']) / 60);
        $allowed = $prevSteps + (int)ceil($elapsedMin * MAX_STEPS_PER_MIN) + JUMP_BUFFER;
        if ($steps > $allowed)
            out(['ok' => false, 'error' => 'Lonjakan langkah tidak wajar untuk selang waktunya.'], 422);
    } else {
        // kiriman pertama hari ini: batasi menurut jam yang sudah lewat hari ini (server)
        $minsToday = (int)date('H') * 60 + (int)date('i');
        if ($day === date('Y-m-d') && $steps > $minsToday * MAX_STEPS_PER_MIN + JUMP_BUFFER + 2000)
            $flagged = 1; // diterima tapi ditandai untuk ditinjau
    }
    $st = $db->prepare('INSERT INTO daily_steps(user_id,day,steps,flagged,updated_at) VALUES(?,?,?,?,?)
        ON CONFLICT(user_id,day) DO UPDATE SET steps=excluded.steps, flagged=excluded.flagged, updated_at=excluded.updated_at');
    $st->execute([$me['id'], $day, $steps, $flagged, time()]);
    out(['ok' => true, 'day' => $day, 'steps' => $steps, 'flagged' => (bool)$flagged]);
}

case 'leaderboard': {
    $me = authUser($db);
    $day = (string)($_GET['day'] ?? date('Y-m-d'));
    if (!validDay($day)) out(['ok' => false, 'error' => 'Tanggal tidak valid.'], 422);
    $ids = array_merge([(int)$me['id']], friendIds($db, (int)$me['id']));
    $rows = [];
    foreach ($ids as $uid) {
        $st = $db->prepare('SELECT u.id,u.username,u.display_name,u.character, COALESCE(d.steps,0) steps
            FROM users u LEFT JOIN daily_steps d ON d.user_id=u.id AND d.day=? WHERE u.id=?');
        $st->execute([$day, $uid]);
        if ($r = $st->fetch()) {
            $rows[] = ['id' => (int)$r['id'], 'username' => $r['username'], 'name' => $r['display_name'],
                       'character' => $r['character'], 'steps' => (int)$r['steps'],
                       'is_me' => (int)$r['id'] === (int)$me['id']];
        }
    }
    usort($rows, fn($a, $b) => $b['steps'] <=> $a['steps'] ?: strcmp($a['name'], $b['name']));
    foreach ($rows as $i => &$r) $r['rank'] = $i + 1;
    unset($r);
    // pengingat masuk yang belum dilihat (diambil saat sinkron; push FCM tahap berikut)
    $st = $db->prepare('SELECT r.id, r.message, r.created_at, u.display_name from_name, u.character from_character
        FROM reminders r JOIN users u ON u.id=r.from_id WHERE r.to_id=? AND r.seen=0 ORDER BY r.created_at');
    $st->execute([$me['id']]);
    $reminders = $st->fetchAll();
    if ($reminders) {
        $st = $db->prepare('UPDATE reminders SET seen=1 WHERE to_id=? AND seen=0');
        $st->execute([$me['id']]);
    }
    out(['ok' => true, 'day' => $day, 'leaderboard' => $rows, 'reminders' => $reminders]);
}

case 'remind': {
    $me = authUser($db);
    $toId = (int)($in['to_id'] ?? 0);
    if (!in_array($toId, friendIds($db, (int)$me['id']), true))
        out(['ok' => false, 'error' => 'Hanya bisa mengingatkan teman.'], 403);
    // anti-spam: maks 3 per hari ke orang yang sama, jeda 1 jam
    $st = $db->prepare('SELECT COUNT(*) c, MAX(created_at) last FROM reminders WHERE from_id=? AND to_id=? AND created_at>?');
    $st->execute([$me['id'], $toId, time() - 86400]);
    $r = $st->fetch();
    if ((int)$r['c'] >= 3) out(['ok' => false, 'error' => 'Batas mengingatkan teman ini hari ini sudah tercapai.'], 429);
    if ($r['last'] && time() - (int)$r['last'] < 3600)
        out(['ok' => false, 'error' => 'Baru saja mengingatkan. Tunggu sebentar lagi.'], 429);
    $msg = cleanName((string)($in['message'] ?? ''), 120);
    if ($msg === '') $msg = $me['display_name'] . ' mengingatkanmu untuk bergerak hari ini.';
    $st = $db->prepare('INSERT INTO reminders(from_id,to_id,message,created_at) VALUES(?,?,?,?)');
    $st->execute([$me['id'], $toId, $msg, time()]);
    $reminderId = (int)$db->lastInsertId();
    fcmPush($db, $toId, ['type' => 'reminder', 'reminder_id' => $reminderId,
        'from_id' => $me['id'], 'from_name' => $me['display_name'],
        'from_character' => $me['character'], 'message' => $msg]);
    out(['ok' => true]);
}

case 'history': {
    $me = authUser($db);
    $ids = array_merge([(int)$me['id']], friendIds($db, (int)$me['id']));
    $inList = implode(',', array_fill(0, count($ids), '?'));
    // langkah saya 14 hari terakhir
    $st = $db->prepare('SELECT day, steps FROM daily_steps WHERE user_id=? ORDER BY day DESC LIMIT 14');
    $st->execute([$me['id']]);
    $mine = $st->fetchAll();
    // juara tiap hari di antara saya + teman (7 hari terakhir yang ada datanya)
    $st = $db->prepare("SELECT d.day, d.steps, u.display_name name, u.character, u.id uid
        FROM daily_steps d JOIN users u ON u.id=d.user_id
        WHERE d.user_id IN ($inList) AND d.day < date('now','localtime')
        ORDER BY d.day DESC, d.steps DESC");
    $st->execute($ids);
    $champions = [];
    foreach ($st->fetchAll() as $r) {
        if (!isset($champions[$r['day']]) && count($champions) < 7) {
            $champions[$r['day']] = ['day' => $r['day'], 'name' => $r['name'], 'character' => $r['character'],
                                     'steps' => (int)$r['steps'], 'is_me' => (int)$r['uid'] === (int)$me['id']];
        }
    }
    out(['ok' => true, 'my_steps' => $mine, 'champions' => array_values($champions)]);
}


case 'health': {
    // Ringkasan air minum, tidur, tantangan mingguan, lencana (v1.13)
    $me = authUser($db);
    $day = (string)($_GET['day'] ?? date('Y-m-d'));
    if (!validDay($day)) out(['ok' => false, 'error' => 'Tanggal tidak valid.'], 422);
    $ids = array_merge([(int)$me['id']], friendIds($db, (int)$me['id']));
    $settings = healthSettings($db, (int)$me['id']);
    $waterRows = []; $sleepRows = []; $weeklyRows = [];
    $weekStart = weekStartOf($day); $weekEnd = date('Y-m-d', strtotime($weekStart . ' +6 days'));
    foreach ($ids as $uid) {
        $st = $db->prepare('SELECT u.id,u.display_name,u.character,
            COALESCE(w.glasses,0) glasses, COALESCE(s.water_target,8) target
            FROM users u LEFT JOIN water_logs w ON w.user_id=u.id AND w.day=?
            LEFT JOIN user_settings s ON s.user_id=u.id WHERE u.id=?');
        $st->execute([$day, $uid]);
        if ($r = $st->fetch()) $waterRows[] = [
            'id' => (int)$r['id'], 'name' => $r['display_name'], 'character' => $r['character'],
            'glasses' => (int)$r['glasses'], 'target' => (int)$r['target'],
            'is_me' => (int)$r['id'] === (int)$me['id']];
        $st = $db->prepare('SELECT u.id,u.display_name,u.character,
            COALESCE(sl.minutes,0) minutes, COALESCE(s.sleep_target_minutes,480) target
            FROM users u LEFT JOIN sleep_logs sl ON sl.user_id=u.id AND sl.day=?
            LEFT JOIN user_settings s ON s.user_id=u.id WHERE u.id=?');
        $st->execute([$day, $uid]);
        if ($r = $st->fetch()) $sleepRows[] = [
            'id' => (int)$r['id'], 'name' => $r['display_name'], 'character' => $r['character'],
            'minutes' => (int)$r['minutes'], 'target' => (int)$r['target'],
            'is_me' => (int)$r['id'] === (int)$me['id']];
        $st = $db->prepare('SELECT u.id,u.display_name,u.character,
            COALESCE(SUM(d.steps),0) total, COUNT(d.day) active_days
            FROM users u LEFT JOIN daily_steps d ON d.user_id=u.id AND d.day BETWEEN ? AND ?
            WHERE u.id=? GROUP BY u.id');
        $st->execute([$weekStart, $weekEnd, $uid]);
        if ($r = $st->fetch()) $weeklyRows[] = [
            'id' => (int)$r['id'], 'name' => $r['display_name'], 'character' => $r['character'],
            'total' => (int)$r['total'], 'active_days' => (int)$r['active_days'],
            'is_me' => (int)$r['id'] === (int)$me['id']];
    }
    usort($waterRows, fn($a, $b) => $b['glasses'] <=> $a['glasses'] ?: strcmp($a['name'], $b['name']));
    usort($sleepRows, fn($a, $b) => $b['minutes'] <=> $a['minutes'] ?: strcmp($a['name'], $b['name']));
    usort($weeklyRows, fn($a, $b) => $b['total'] <=> $a['total'] ?: strcmp($a['name'], $b['name']));
    $st = $db->prepare('SELECT glasses FROM water_logs WHERE user_id=? AND day=?');
    $st->execute([$me['id'], $day]); $myWater = (int)($st->fetch()['glasses'] ?? 0);
    $st = $db->prepare('SELECT minutes, bed_time, wake_time FROM sleep_logs WHERE user_id=? AND day=?');
    $st->execute([$me['id'], $day]); $mySleep = $st->fetch() ?: ['minutes' => 0, 'bed_time' => '', 'wake_time' => ''];
    $st = $db->prepare('SELECT points FROM weekly_claims WHERE user_id=? AND week_start=?');
    $st->execute([$me['id'], $weekStart]); $claim = $st->fetch();
    // statistik lencana
    $st = $db->prepare('SELECT COALESCE(MAX(steps),0) mx, COALESCE(SUM(steps),0) tot FROM daily_steps WHERE user_id=?');
    $st->execute([$me['id']]); $stepStats = $st->fetch();
    $st = $db->prepare('SELECT COUNT(*) c FROM water_logs w LEFT JOIN user_settings s ON s.user_id=w.user_id
        WHERE w.user_id=? AND w.glasses >= COALESCE(s.water_target,8)');
    $st->execute([$me['id']]); $waterTargetDays = (int)$st->fetch()['c'];
    $st = $db->prepare('SELECT COUNT(*) c FROM sleep_logs sl LEFT JOIN user_settings s ON s.user_id=sl.user_id
        WHERE sl.user_id=? AND sl.minutes >= COALESCE(s.sleep_target_minutes,480)');
    $st->execute([$me['id']]); $sleepTargetDays = (int)$st->fetch()['c'];
    $st = $db->prepare('SELECT badge_id FROM user_badges WHERE user_id=?');
    $st->execute([$me['id']]); $badges = array_column($st->fetchAll(), 'badge_id');
    out(['ok' => true, 'day' => $day,
        'water' => ['glasses' => $myWater, 'target' => $settings['water_target'],
                    'leaderboard' => $waterRows],
        'sleep' => ['minutes' => (int)$mySleep['minutes'], 'bed_time' => $mySleep['bed_time'],
                    'wake_time' => $mySleep['wake_time'],
                    'target_minutes' => $settings['sleep_target_minutes'],
                    'reminder_time' => $settings['sleep_reminder_time'],
                    'leaderboard' => $sleepRows],
        'weekly' => ['week_start' => $weekStart, 'week_end' => $weekEnd,
                     'goal' => WEEKLY_GOAL, 'goal2' => WEEKLY_GOAL2,
                     'claimed_points' => $claim ? (int)$claim['points'] : 0,
                     'leaderboard' => $weeklyRows],
        'stats' => ['max_daily_steps' => (int)$stepStats['mx'],
                    'total_steps' => (int)$stepStats['tot'],
                    'friend_count' => count($ids) - 1,
                    'water_target_days' => $waterTargetDays,
                    'sleep_target_days' => $sleepTargetDays],
        'badges' => $badges]);
}

case 'water': {
    $me = authUser($db);
    $day = (string)($in['day'] ?? date('Y-m-d'));
    if (!validDay($day)) out(['ok' => false, 'error' => 'Tanggal tidak valid.'], 422);
    $glasses = max(0, min(30, (int)($in['glasses'] ?? 0)));
    $target = max(1, min(20, (int)($in['target'] ?? 8)));
    $st = $db->prepare('INSERT INTO water_logs(user_id,day,glasses,updated_at) VALUES(?,?,?,?)
        ON CONFLICT(user_id,day) DO UPDATE SET glasses=excluded.glasses, updated_at=excluded.updated_at');
    $st->execute([$me['id'], $day, $glasses, time()]);
    saveHealthSettings($db, (int)$me['id'], ['water_target' => $target]);
    out(['ok' => true, 'day' => $day, 'glasses' => $glasses, 'target' => $target]);
}

case 'sleep': {
    $me = authUser($db);
    $day = (string)($in['day'] ?? date('Y-m-d'));
    if (!validDay($day)) out(['ok' => false, 'error' => 'Tanggal tidak valid.'], 422);
    $minutes = max(0, min(1440, (int)($in['minutes'] ?? 0)));
    $bed = preg_match('/^\d{2}:\d{2}$/', (string)($in['bed_time'] ?? '')) ? $in['bed_time'] : '';
    $wake = preg_match('/^\d{2}:\d{2}$/', (string)($in['wake_time'] ?? '')) ? $in['wake_time'] : '';
    $target = max(240, min(720, (int)($in['target_minutes'] ?? 480)));
    $reminder = preg_match('/^\d{2}:\d{2}$/', (string)($in['reminder_time'] ?? ''))
        ? $in['reminder_time'] : '22:00';
    $st = $db->prepare('INSERT INTO sleep_logs(user_id,day,minutes,bed_time,wake_time,updated_at)
        VALUES(?,?,?,?,?,?) ON CONFLICT(user_id,day) DO UPDATE SET
        minutes=excluded.minutes, bed_time=excluded.bed_time,
        wake_time=excluded.wake_time, updated_at=excluded.updated_at');
    $st->execute([$me['id'], $day, $minutes, $bed, $wake, time()]);
    saveHealthSettings($db, (int)$me['id'],
        ['sleep_target_minutes' => $target, 'sleep_reminder_time' => $reminder]);
    out(['ok' => true, 'day' => $day, 'minutes' => $minutes,
         'target_minutes' => $target, 'reminder_time' => $reminder]);
}

case 'weekly_claim': {
    $me = authUser($db);
    $weekStart = (string)($in['week_start'] ?? '');
    if (!validDay($weekStart) || weekStartOf($weekStart) !== $weekStart)
        out(['ok' => false, 'error' => 'Minggu tidak valid.'], 422);
    $weekEnd = date('Y-m-d', strtotime($weekStart . ' +6 days'));
    $st = $db->prepare('SELECT points FROM weekly_claims WHERE user_id=? AND week_start=?');
    $st->execute([$me['id'], $weekStart]);
    if ($old = $st->fetch())
        out(['ok' => true, 'already' => true, 'points' => (int)$old['points']]);
    $st = $db->prepare('SELECT COALESCE(SUM(steps),0) total FROM daily_steps
        WHERE user_id=? AND day BETWEEN ? AND ?');
    $st->execute([$me['id'], $weekStart, $weekEnd]);
    $total = (int)$st->fetch()['total'];
    $points = $total >= WEEKLY_GOAL2 ? 200 : ($total >= WEEKLY_GOAL ? 100 : 0);
    if ($points <= 0)
        out(['ok' => false, 'error' => 'Tantangan mingguan belum tercapai.', 'total' => $total], 422);
    $st = $db->prepare('INSERT INTO weekly_claims(user_id,week_start,points,claimed_at) VALUES(?,?,?,?)');
    $st->execute([$me['id'], $weekStart, $points, time()]);
    out(['ok' => true, 'already' => false, 'points' => $points, 'total' => $total]);
}

case 'badges': {
    $me = authUser($db);
    $ids = $in['badge_ids'] ?? [];
    if (!is_array($ids)) $ids = [];
    $st = $db->prepare('INSERT OR IGNORE INTO user_badges(user_id,badge_id,earned_at) VALUES(?,?,?)');
    foreach ($ids as $id) {
        $id = preg_replace('/[^a-z0-9_]/', '', strtolower((string)$id));
        if ($id !== '' && strlen($id) <= 40) $st->execute([$me['id'], $id, time()]);
    }
    $st = $db->prepare('SELECT badge_id FROM user_badges WHERE user_id=?');
    $st->execute([$me['id']]);
    out(['ok' => true, 'badges' => array_column($st->fetchAll(), 'badge_id')]);
}


case 'send_message': {
    $me = authUser($db);
    $toId = (int)($in['to_id'] ?? 0);
    requireFriend($db, $me, $toId);
    checkMessageRate($db, (int)$me['id']);
    $kind = (string)($in['kind'] ?? 'text');
    if ($kind === 'text') {
        $body = mb_substr(trim((string)($in['body'] ?? '')), 0, 2000);
        if ($body === '') out(['ok' => false, 'error' => 'Pesan kosong.'], 422);
        $m = insertMessage($db, (int)$me['id'], $toId, 'text', $body, '', '');
        fcmPush($db, $toId, chatPushData($me, $m));
        out(['ok' => true, 'message' => $m]);
    }
    if ($kind === 'sticker') {
        $sticker = (string)($in['sticker_id'] ?? '');
        $parts = explode('_', $sticker);
        if (count($parts) !== 2 || !in_array($parts[0], STICKER_CHARACTERS, true)
            || !in_array($parts[1], STICKER_EXPRESSIONS, true))
            out(['ok' => false, 'error' => 'Stiker tidak dikenal.'], 422);
        $m = insertMessage($db, (int)$me['id'], $toId, 'sticker', '', '', $sticker);
        fcmPush($db, $toId, chatPushData($me, $m));
        out(['ok' => true, 'message' => $m]);
    }
    out(['ok' => false, 'error' => 'Jenis pesan tidak dikenal.'], 422);
}

case 'send_photo': {
    $me = authUser($db);
    $toId = (int)($_POST['to_id'] ?? 0);
    requireFriend($db, $me, $toId);
    checkMessageRate($db, (int)$me['id']);
    $file = $_FILES['photo'] ?? null;
    if (!$file || ($file['error'] ?? UPLOAD_ERR_NO_FILE) !== UPLOAD_ERR_OK
        || !is_uploaded_file($file['tmp_name'] ?? ''))
        out(['ok' => false, 'error' => 'Foto tidak terkirim.'], 422);
    if ((int)$file['size'] <= 0 || (int)$file['size'] > MAX_PHOTO_BYTES)
        out(['ok' => false, 'error' => 'Foto terlalu besar, maks 2 MB.'], 422);
    $info = @getimagesize($file['tmp_name']);
    $exts = ['image/jpeg' => 'jpg', 'image/png' => 'png', 'image/webp' => 'webp'];
    if (!$info || !isset($exts[$info['mime'] ?? '']))
        out(['ok' => false, 'error' => 'File bukan gambar JPG, PNG, atau WebP.'], 422);
    $uploadDir = __DIR__ . '/uploads';
    if (!is_dir($uploadDir)) { @mkdir($uploadDir, 0755, true); }
    $name = bin2hex(random_bytes(24)) . '.' . $exts[$info['mime']];
    if (!move_uploaded_file($file['tmp_name'], $uploadDir . '/' . $name))
        out(['ok' => false, 'error' => 'Foto gagal disimpan. Periksa izin folder uploads.'], 500);
    $m = insertMessage($db, (int)$me['id'], $toId, 'photo', '', 'uploads/' . $name, '');
    fcmPush($db, $toId, chatPushData($me, $m));
    out(['ok' => true, 'message' => $m]);
}

case 'conversation': {
    $me = authUser($db);
    $friendId = (int)($_GET['friend_id'] ?? 0);
    requireFriend($db, $me, $friendId);
    $afterId = (int)($_GET['after_id'] ?? 0);
    if ($afterId > 0) {
        $st = $db->prepare('SELECT * FROM messages WHERE id>? AND
            ((sender_id=? AND receiver_id=?) OR (sender_id=? AND receiver_id=?))
            ORDER BY id ASC LIMIT 100');
        $st->execute([$afterId, $me['id'], $friendId, $friendId, $me['id']]);
        $rows = $st->fetchAll();
    } else {
        $st = $db->prepare('SELECT * FROM messages WHERE
            ((sender_id=? AND receiver_id=?) OR (sender_id=? AND receiver_id=?))
            ORDER BY id DESC LIMIT 100');
        $st->execute([$me['id'], $friendId, $friendId, $me['id']]);
        $rows = array_reverse($st->fetchAll());
    }
    $st = $db->prepare('SELECT COALESCE(MAX(id),0) m FROM messages
        WHERE sender_id=? AND receiver_id=? AND read_at IS NOT NULL');
    $st->execute([$me['id'], $friendId]);
    out(['ok' => true, 'messages' => array_map('messageRow', $rows),
         'friend_read_up_to' => (int)$st->fetch()['m']]);
}

case 'conversations': {
    $me = authUser($db);
    $list = [];
    foreach (friendIds($db, (int)$me['id']) as $fid) {
        $st = $db->prepare('SELECT COUNT(*) c FROM messages WHERE sender_id=? AND receiver_id=? AND read_at IS NULL');
        $st->execute([$fid, $me['id']]);
        $unread = (int)$st->fetch()['c'];
        $st = $db->prepare('SELECT * FROM messages WHERE
            ((sender_id=? AND receiver_id=?) OR (sender_id=? AND receiver_id=?))
            ORDER BY id DESC LIMIT 1');
        $st->execute([$me['id'], $fid, $fid, $me['id']]);
        $last = $st->fetch();
        $list[] = ['friend_id' => $fid, 'unread' => $unread,
                   'last_message' => $last ? messageRow($last) : null];
    }
    out(['ok' => true, 'conversations' => $list]);
}

case 'mark_read': {
    $me = authUser($db);
    $friendId = (int)($in['friend_id'] ?? 0);
    requireFriend($db, $me, $friendId);
    $st = $db->prepare('UPDATE messages SET read_at=? WHERE sender_id=? AND receiver_id=? AND read_at IS NULL');
    $st->execute([time(), $friendId, $me['id']]);
    out(['ok' => true]);
}

case 'new_messages': {
    $me = authUser($db);
    $afterId = (int)($_GET['after_id'] ?? 0);
    $st = $db->prepare('SELECT m.*, u.display_name sender_name, u.character sender_character
        FROM messages m JOIN users u ON u.id=m.sender_id
        WHERE m.receiver_id=? AND m.id>? ORDER BY m.id ASC LIMIT 50');
    $st->execute([$me['id'], $afterId]);
    $rows = [];
    foreach ($st->fetchAll() as $r) {
        $m = messageRow($r);
        $m['sender_name'] = $r['sender_name'];
        $m['sender_character'] = $r['sender_character'];
        $rows[] = $m;
    }
    out(['ok' => true, 'messages' => $rows]);
}

case 'register_fcm_token': {
    $me = authUser($db);
    $token = trim((string)($in['fcm_token'] ?? ''));
    if ($token === '' || strlen($token) > 4096)
        out(['ok' => false, 'error' => 'Token FCM tidak valid.'], 422);
    $st = $db->prepare('INSERT INTO fcm_tokens(user_id,token,updated_at) VALUES(?,?,?)
        ON CONFLICT(user_id,token) DO UPDATE SET updated_at=excluded.updated_at');
    $st->execute([$me['id'], $token, time()]);
    out(['ok' => true]);
}

case 'unregister_fcm_token': {
    $me = authUser($db);
    $token = trim((string)($in['fcm_token'] ?? ''));
    if ($token !== '') {
        $st = $db->prepare('DELETE FROM fcm_tokens WHERE user_id=? AND token=?');
        $st->execute([$me['id'], $token]);
    }
    out(['ok' => true]);
}

default:
    out(['ok' => false, 'error' => 'Aksi tidak dikenal.'], 404);
}
} catch (Throwable $e) {
    out(['ok' => false, 'error' => 'Kesalahan server.'], 500);
}
