/** The activation API accepts either contact in the request body. */
export function activationContactBody(value: string): { email: string } | { phone: string } {
  const contact = value.trim();
  return contact.includes('@') ? { email: contact } : { phone: contact };
}
