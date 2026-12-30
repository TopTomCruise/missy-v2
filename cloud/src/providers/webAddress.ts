/**
 * 票 #530：哪些網址和位址可以連。純函式；看不懂的一律當內部（fail closed）。
 */

/** 只在內部網路有意義的網域尾巴。 */
const PRIVATE_SUFFIXES = new Set(["arpa", "corp", "home", "internal", "intranet", "lan", "local", "localhost", "onion"]);

/**
 * 只准公開網站的樣子：http／https、預設連接埠、沒有帳密、有網域名稱。
 * 直接寫 IP 的一律不讀（公司網站不會這樣給；十進位、八進位寫法在 `URL` 裡已經正規化成點分十進位）。
 */
export function isPublicWebUrl(url: URL): boolean {
  if (url.protocol !== "http:" && url.protocol !== "https:") return false;
  if (url.username !== "" || url.password !== "" || url.port !== "") return false;
  const host = url.hostname.replace(/\.+$/, "");
  if (host.startsWith("[") || /^\d+(?:\.\d+){3}$/.test(host)) return false;
  const labels = host.split(".");
  return labels.length > 1 && labels.every((label) => label !== "") && !PRIVATE_SUFFIXES.has(labels.at(-1)!);
}

function ipv4(address: string): readonly number[] | null {
  const parts = address.split(".");
  if (parts.length !== 4 || !parts.every((part) => /^\d{1,3}$/.test(part) && Number(part) <= 255)) return null;
  return parts.map(Number);
}

function isPublicIpv4([a, b, c, d]: readonly number[]): boolean {
  if (a === undefined || b === undefined || c === undefined || d === undefined) return false;
  if (a === 0 || a === 10 || a === 127 || a >= 224) return false;
  if (a === 100 && b >= 64 && b <= 127) return false;
  if (a === 169 && b === 254) return false;
  if (a === 172 && b >= 16 && b <= 31) return false;
  if (a === 192 && (b === 168 || (b === 0 && (c === 0 || c === 2)) || (b === 88 && c === 99))) return false;
  if (a === 198 && (b === 18 || b === 19 || (b === 51 && c === 100))) return false;
  if (a === 203 && b === 0 && c === 113) return false;
  // Azure 的平台服務位址，雖然落在公開區段。
  return !(a === 168 && b === 63 && c === 129 && d === 16);
}

/** IPv6 前兩組；`::` 開頭的兩組是 0。寫法不對回 null。 */
function ipv6Head(address: string): readonly [number, number] | null {
  if (!/^[0-9a-fA-F:.]+$/.test(address) || !address.includes(":")) return null;
  const groups = address.split(":");
  const group = (text: string | undefined): number | null => (text === undefined || !/^[0-9a-fA-F]{0,4}$/.test(text) ? null : Number.parseInt(text || "0", 16));
  const first = group(groups[0]);
  // `2001::1` 第二組是省略掉的 0。
  const second = group(groups[1]);
  return first === null || second === null ? null : [first, second];
}

/** 這個位址是不是網際網路上的公開位址。 */
export function isPublicAddress(address: string): boolean {
  const v4 = ipv4(address);
  if (v4 !== null) return isPublicIpv4(v4);
  const head = ipv6Head(address);
  if (head === null) return false;
  const [first, second] = head;
  // 只認全球單播 2000::/3；迴路、鏈路本地、ULA、群播、IPv4 對映與轉換前綴都在這之外。
  if (first < 0x2000 || first > 0x3fff) return false;
  // 2001::/23（含 Teredo）、文件用、6to4（裡面包著 IPv4）。
  if (first === 0x2001 && (second < 0x200 || second === 0xdb8)) return false;
  return first !== 0x2002 && !(first === 0x3fff && second < 0x1000);
}
