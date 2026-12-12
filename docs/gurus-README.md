# Guru manifest — how to list a teacher

The **Book a Class** screen lists independent, verified singing teachers for
1-on-1 online classes. The list lives in `docs/gurus.json` and is fetched by
the app from
`https://raw.githubusercontent.com/sriharshaduppalli/SwaraLab/main/docs/gurus.json`
— adding, pausing, or removing a teacher never needs an app update.

## SwaraLab's role (important)

SwaraLab is **only a connector**. Classes are booked and paid **directly
between the singer and the teacher** through the teacher's own channel
(booking link, WhatsApp, or email). SwaraLab:

- takes **no commission** and never processes class payments,
- never stores student payment details,
- displays each teacher's fee as information only.

This keeps the app inside Google Play's person-to-person services rules and
SwaraLab's own no-payments promise.

## Teacher verification checklist (all required before `enabled: true`)

1. **Real identity & experience** — full name, verified teaching background
   (gurukul training, performance career, or documented teaching experience).
2. **Sample lesson** — the team has attended or reviewed a demo class.
3. **Consent** — the teacher has agreed to be listed and to handle bookings
   and payments directly with students.
4. **Contact channel works** — at least one of `bookingUrl`,
   `whatsappNumber`, or `contactEmail` was tested end-to-end.
5. **No misrepresentation** — the `feeText` matches what the teacher actually
   charges.

## Entry format

```json
{
  "id": "guru-meera-iyer",
  "name": "Meera Iyer",
  "title": "Carnatic vocal coach",
  "specialty": "Carnatic · Varnam to Kriti · beginner friendly",
  "languagesTaught": ["Carnatic"],
  "languagesSpoken": ["Tamil", "English"],
  "experienceYears": 12,
  "sessionMinutes": 45,
  "feeText": "₹900 / 45 min",
  "bio": "One or two sentences about the teacher.",
  "bookingUrl": "https://calendly.com/…",      // preferred: opens directly
  "whatsappNumber": "919999999999",             // or wa.me chat with prefilled text
  "contactEmail": "teacher@example.com",        // or prefilled email
  "enabled": true
}
```

- Set `"enabled": false` to pause a teacher without deleting the entry —
  the app only ever shows enabled teachers.
- The app tries `bookingUrl` first, then WhatsApp (with a prefilled
  introduction message), then email.
- Optional root field `"notifyEmail"`: when no teacher is enabled, the empty
  state shows a **"Tell me when teachers arrive"** button that composes an
  email to that address. Leave it out (or null) to hide the button.
