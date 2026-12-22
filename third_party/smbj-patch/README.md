# smbj 0.15.0, patched

`app/libs/smbj-0.15.0-toolkit.jar` is smbj 0.15.0 from Maven Central with one class rebuilt from
`SMBSessionBuilder.java` here. The changes are marked "Toolkit TV patch":

- `guestSigning`: when the PC requires signing (Windows 11 24H2 does by default), smbj refuses any
  guest login. VLC (libsmb2) signs with the key of the empty password instead; the patch lets the
  app do the same (`GUEST_SIGNING_ON`) or go on unsigned (`GUEST_SIGNING_OFF`).
- `deriveKeys` derives the keys of such a signed guest session, and skips sessions with no key
  (anonymous logins crashed with a NullPointerException on SMB 3.1.1).

Rebuild the jar with `sh third_party/smbj-patch/build.sh` from the repository root.
