# Release APK signing with GitHub Actions

This project signs release APKs in GitHub Actions. The private release keystore is supplied to the temporary GitHub-hosted runner as an encrypted repository secret; it is never committed to Git.

## Files needed locally

Keep these files on your own computer:

- `release.keystore`: the keystore containing the release private key and its certificate.
- `keystore.properties`: local Gradle configuration containing the keystore path, keystore password, alias and key password.

Both are excluded from Git by `.gitignore`. Do not upload either file to an issue, pull request, chat, or repository commit. Do not publish the private key or passwords.

## 1. Confirm the alias and certificate fingerprint

Open PowerShell in the folder containing the two files. Read only the non-secret alias line from the properties file:

```powershell
Get-Content .\keystore.properties | Where-Object { $_ -match '^\s*keyAlias\s*=' }
```

Then ask Java's keytool to show the certificate information. It will prompt for the keystore password; type it locally:

```powershell
keytool -list -v -keystore .\release.keystore | Select-String 'Alias name:|SHA256:'
```

Record the alias and SHA-256 certificate fingerprint. The fingerprint is public certificate information, not the private key. Do not share the password or the contents of the keystore.

## 2. Add GitHub Actions repository secrets

Open the repository's **Settings → Secrets and variables → Actions → Repository secrets** page and create these five secrets:

| Secret name | Value |
|---|---|
| `POCKET_TTS_KEYSTORE_BASE64` | Base64 encoding of the complete `release.keystore` file |
| `POCKET_TTS_KEYSTORE_PASSWORD` | The keystore password |
| `POCKET_TTS_KEY_PASSWORD` | The password for the selected private-key entry |
| `POCKET_TTS_KEY_ALIAS` | The alias shown by keytool / `keyAlias` in the properties file |
| `POCKET_TTS_EXPECTED_CERT_SHA256` | The certificate's SHA-256 fingerprint |

The certificate fingerprint may be entered with or without colon separators. The workflow normalizes the formatting before comparison.

The two passwords may be the same if that is how the keystore was created.

### Encode the keystore on Windows

The following PowerShell command creates a temporary Base64 text file. It does not print the keystore or password:

```powershell
$encodedFile = Join-Path $env:TEMP 'pocket-tts-release-keystore-base64.txt'
[System.IO.File]::WriteAllText(
    $encodedFile,
    [Convert]::ToBase64String([System.IO.File]::ReadAllBytes((Resolve-Path .\release.keystore))),
    [System.Text.Encoding]::ASCII
)
```

Use that file's contents as the `POCKET_TTS_KEYSTORE_BASE64` secret value, then remove the temporary file:

```powershell
Remove-Item $encodedFile -Force
```

The Base64 text is still secret material: anyone who obtains it can reconstruct the keystore. Do not put it in a normal text file, email, source control, or chat. With GitHub CLI installed and authenticated (`gh auth login`), PowerShell can send the temporary file to GitHub CLI without placing its contents in command arguments:

```powershell
$ghCommand = 'gh secret set POCKET_TTS_KEYSTORE_BASE64 --repo mhussaincov92/pocket-tts-android < "' + $encodedFile + '"'
cmd.exe /d /c $ghCommand
if ($LASTEXITCODE -ne 0) { throw "GitHub CLI could not save the keystore secret." }
Remove-Item $encodedFile -Force
```

This sends the file as standard input. Do not run this until GitHub CLI is authenticated to the account that owns the repository.

## 3. How the release workflow uses the secrets

When a trusted `v*` tag is pushed, the release workflow:

1. Runs the core JVM tests.
2. Writes the decoded keystore into the runner's temporary directory.
3. Builds the release APK using the configured alias and passwords.
4. Verifies the APK signature and compares its certificate fingerprint with `POCKET_TTS_EXPECTED_CERT_SHA256`.
5. Refuses to publish if the signature is a debug key, the expected fingerprint is missing, or the certificate doesn't match.
6. Publishes the signed APK and its SHA-256 checksum to GitHub Releases.

The private key is available to the signing job while it runs. This is encrypted-at-rest GitHub Actions secret storage, not HSM-backed signing. GitHub-hosted runners are temporary; the runner environment is discarded after the job.

## 4. Key continuity

Back up `release.keystore` securely in at least two protected locations. Losing the private key means future APKs cannot be signed as updates with the same signing identity. Keep the passwords in a password manager. Never replace the keystore casually after a release has been published.

If a non-exportable hardware or cloud HSM key is required, use a signing service with an Android-compatible PKCS#11/JCA provider and short-lived GitHub OIDC authentication. That is a different signing integration; a public certificate alone cannot perform APK signing.
