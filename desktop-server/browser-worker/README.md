# AIFlow Browser Worker (Chrome / Edge)
1. Download and unzip the archive.
2. In Chrome open chrome://extensions (Edge: edge://extensions). Turn on Developer mode and choose Load unpacked. Select the extracted folder containing manifest.json.
3. Open AIFlow, sign in, select Browser Worker, and create a pairing token. Open the extension, paste the token, and connect.
4. Create a workflow using Manual + Browser Task, configure its starting HTTPS URL and CSS-selector steps, and run it. Claim the queued task in the extension.
5. Open the target website. Sign in normally as needed. Reopen the extension on that tab to review and execute each browser step. Verify any form submission before marking it complete. Review the extracted output before sending it back to AIFlow.
The extension works in your existing local browser; it does not run unattended or bypass website controls. No password is stored in cloud job specifications. Pairing tokens expire after seven days and may be revoked from AIFlow. Result text sent to AIFlow is stored in your cloud execution history, so redact it before submitting.
