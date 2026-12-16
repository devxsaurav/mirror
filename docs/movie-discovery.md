# Movie discovery

Home keeps Continue Watching and the selected catalog together. Explore gives worldwide movie discovery its own destination. Trending and Highly rated each have a row so viewers can compare popularity and audience scores without switching modes.

## Browsing Explore

Scroll vertically to browse different genres and horizontally to see more films in a row. To compare popular comedies with the best-rated comedies, select Comedy at the top. Both rankings now show comedies. Clear the filter to bring back the genre rows.

## Reading the results

- Trending follows Cinemeta’s popular movie catalog order. It does not measure changes in Mirror viewing activity or imply that IMDb published a trending chart.
- Highly rated uses a sample of popular and featured movies with IMDb scores of at least 7 out of 10. The featured feed may contain unrated movies and arrives unsorted. This is a selection, not a complete all-time ranking.
- The selected genre applies to both views. Check returned genres before showing cards because the remote catalog sometimes includes unrelated entries.
- A worldwide listing does not guarantee availability in Mirror. Use the preview to check the title, synopsis and year, then look for a playable catalog match. Only a Mirror catalog ID can open a playable title.
- A maturity certificate describes the audience. It cannot serve as an audience score. Missing scores should stay absent.

## Source checks

Cinemeta is a third-party metadata service. Movie and series queries require no account or API key. A fallback lookup sends the title to Cinemeta. Keep Mirror session credentials out of these requests.

| Check | Expected behavior |
| --- | --- |
| Launch into Home | No worldwide movie rows or discovery feed requests until Explore opens. |
| Open a movie and return | Keep the selected genre and return to the same row and poster. On TV, restore remote focus. |
| One row fails to load | Keep other rows usable and offer a retry for the affected row. |
| The Matrix (1999) | Search may return only a name, releaseInfo and IMDb ID. Fetch metadata for tt0133093 to obtain the score. |
| Breaking Bad (2008–2013) | Match the series using 2008. If search lacks a score, verify the metadata for tt0903747. |
| Movie and series sharing a title | Keep lookups and cache entries separate by type. |
| Dune (1984) and Dune (2021) | Each release must resolve to its own IMDb ID. Omit uncertain results. |
| Provider supplies an explicit IMDb score | Show it once, alongside title metadata, without waiting for enrichment. |
| Only an age certificate or an invalid score is present | Keep the certificate distinct. No zero placeholder or fabricated rating. |
| Quickly change genres while a request is pending | Only the most recent selection can update the visible results. |
| One ranking feed fails | Keep usable results from the other feed. |
| No catalog match | Keep the preview accessible and allow the viewer to return to the same row. |
| Offline or slow metadata service | Ordinary browsing and playback remain available. |

Use fixed fixtures for automated tests. Live popularity order, release availability and ratings change over time.
