# Someone with many IPv6 networks gets every limit of an address thousands of times
- **Found during:** 024
- **Location:** services/core/src/main/kotlin/dev/danya/tastebuds/core/platform/ratelimit/ClientKeys.kt (`IpClientKeyResolver.keyFor`);
  used by the rate limits, by `per-address-and-day` in application.yaml and by the limits of the media sources (`MediaSources.kt`)
- **Severity:** security
- **What:** An IPv6 address counts by its /64 network. Hosting providers and tunnel services give one customer a /48, some for
  free, and that is 65,536 such networks. Nothing counts them together, and nothing limits all takes of the service.
  Found by reading the code, not tried out.
- **Why it matters:** One address can save 2,000 takes a day with up to 16 KB of text each, about 32 MB. With a /48 only the
  speed of the service is the limit, so one person can fill the database. Two or three /64 networks are also enough to
  use up what all of us may ask Wikidata, and then nobody finds anything new. The limits that 021 brings
  for sessions and matches count in the same way.
- **Suggested fix:** Count an IPv6 address in a second bucket by its /48 too, with a limit some times higher, and give the
  takes that are saved in a day a ceiling for the whole service, high enough that only an attack reaches it.
