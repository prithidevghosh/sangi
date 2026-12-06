# Incoming SMS protection

After joining a family, open **Settings → Incoming SMS protection → Turn on**. Allow Android SMS and notification permissions. The registered family account must have opened its dashboard so its verified phone number is available. On a dual-SIM phone, select a default SMS SIM in Android settings.

Android delivers new carrier text messages to Sangi. This does not scan inbox history, WhatsApp or RCS conversations. Most reviews need internet access. High-risk on-device checks can warn immediately while the phone is offline. The warning uses the same Sulafat voice and Gemini Live model as a Sangi conversation. If Live is unavailable, Sangi plays a verified rendering of the same words from that voice. Android plays the spoken warning through the “Spoken SMS fraud warnings” notification channel. Volume, silent mode and Do Not Disturb apply.

For a high-risk finding the phone records the category in the linked family's journal, obtains the verified recipient from the server, and sends a regular text using the phone's SIM. The SMS explains the risk without forwarding the original message. Normal and inconclusive messages generate no family alert. Turn protection off in the same Settings control.

## How the reviewer decides

| Evidence in the selected text | What Sangi tells the user | Guidance |
| --- | --- | --- |
| Someone asks the user to disclose a login or payment secret | Strong warning. Keep the code private and independently contact the provider. A code notification with a warning to keep it private gets different advice. | [FTC verification-code guidance](https://consumer.ftc.gov/consumer-alerts/2024/03/whats-verification-code-why-would-someone-ask-me-it) |
| A refund requires the user to scan a payment QR or enter their UPI PIN | Check the balance in the payment app. | [NPCI fraud awareness](https://www.npci.org.in/fraud-awareness) |
| Supposed support asks for control of the phone, or threatens account closure and supplies a callback or link | Keep screen access off and independently open the provider’s app or call its known number. | [RBI fraud guide](https://rbi.org.in/commonman/Upload/english/Content/PDFs/English%20BEAWARE.pdf), [FTC impersonation guidance](https://consumer.ftc.gov/articles/how-recognize-and-report-spam-text-messages) |
| A supposed official threatens digital arrest and demands payment | Stop engaging and verify through the agency. | [Ministry of Home Affairs digital-arrest advisory](https://crpf.mha.gov.in/Upload/MediaGallery/SPL_EDITION_CYBERBYTE_OCTOBER_2026_ENGLISH.pdf#page=2) |
| A claimed relative asks for urgent help from a new number | Verify independently. An unfamiliar number alone does not trigger a family alert. | [FTC impersonator guidance](https://consumer.ftc.gov/features/pass-it-on/impersonator-scams/business-impersonator-scams) |

Google Messages also flags suspicious delivery and job requests. Sangi distinguishes an ordinary job offer from a demand to pay to unlock earnings. [Google Messages scam protections](https://security.googleblog.com/2024/10/5-new-protections-on-google-messages.html), [Indian cyber-hygiene guidance](https://crpf.mha.gov.in/Upload/MediaGallery/SPL_EDITION_CYBERBYTE_OCTOBER_2026_ENGLISH.pdf#page=13)

Gemini receives the incoming SMS, with numbers, email-like addresses and web URLs masked by the phone. Names and other prose may remain. It has no tools for opening links, placing calls, sending messages or making payments. It returns an allowlisted signal and a literal evidence span. The backend checks that span against the input and selects reviewed advice. A high-risk device rule survives a benign model answer. Invalid, interrupted or unavailable model responses fall back to the device rules. “No obvious scam signs” describes the wording. It does not authenticate a person, an account balance or a payment.
