/**
 * The cryptography of what a device keeps while it waits for the connection: AES-GCM with a
 * 256-bit key the server holds for one account. The key is imported as non-extractable and lives
 * in memory only; nothing here ever writes it anywhere.
 */

/** Whether this browser can do it at all (Web Crypto needs a secure context: https or localhost). */
export function offlineCryptoAvailable(): boolean {
  return (
    typeof crypto !== 'undefined' && !!crypto.subtle && typeof crypto.randomUUID === 'function'
  );
}

function bytesOf(base64: string): Uint8Array {
  const binary = atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
  return bytes;
}

/** The account's key, from the server's Base64 answer. */
export function importCaptureKey(base64: string): Promise<CryptoKey> {
  return crypto.subtle.importKey('raw', bytesOf(base64) as BufferSource, 'AES-GCM', false, [
    'encrypt',
    'decrypt',
  ]);
}

/** The opaque name of an account on this device (hex SHA-256): never the account's own id. */
export async function captureOwner(userId: string): Promise<string> {
  const digest = await crypto.subtle.digest(
    'SHA-256',
    new TextEncoder().encode(`hms-offline-owner:${userId}`) as BufferSource,
  );
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('');
}

export interface Sealed {
  iv: Uint8Array;
  data: ArrayBuffer;
}

/**
 * Encrypts a value. `bound` (the set's identifier and its owner) is authenticated with it, so a
 * stored content moved under another identifier or another account does not open.
 */
export async function seal(key: CryptoKey, value: unknown, bound: string): Promise<Sealed> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const data = await crypto.subtle.encrypt(
    {
      name: 'AES-GCM',
      iv: iv as BufferSource,
      additionalData: new TextEncoder().encode(bound) as BufferSource,
    },
    key,
    new TextEncoder().encode(JSON.stringify(value)) as BufferSource,
  );
  return { iv, data };
}

/** Decrypts a value; rejects when the key, the content or `bound` is not the one it was sealed with. */
export async function unseal<T>(key: CryptoKey, sealed: Sealed, bound: string): Promise<T> {
  const plain = await crypto.subtle.decrypt(
    {
      name: 'AES-GCM',
      iv: sealed.iv as BufferSource,
      additionalData: new TextEncoder().encode(bound) as BufferSource,
    },
    key,
    sealed.data,
  );
  return JSON.parse(new TextDecoder().decode(plain)) as T;
}
