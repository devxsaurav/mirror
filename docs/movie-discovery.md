# Movie discovery

Mirror separates two questions a viewer might ask. Trending shows what is popular worldwide. Highly rated helps someone who already knows the genre they want and wants a short list sorted by IMDb score.

## Reading the results

- Trending follows Cinemeta’s popular movie catalog order. It does not measure changes in Mirror viewing activity or imply that IMDb published a trending chart.
- Highly rated uses a sample of popular and featured movies with IMDb scores of at least 7 out of 10. The featured feed may contain unrated movies and arrives unsorted. This is a selection, not a complete all-time ranking.
- The selected genre applies to both views. Check returned genres before showing cards because the remote catalog sometimes includes unrelated entries.
- A worldwide listing does not guarantee availability in Mirror. Use the preview to check the title, synopsis and year, then look for a playable catalog match. Only a Mirror catalog ID can open a playable title.
- A maturity certificate describes the audience. It cannot serve as an audience score. Missing scores should stay absent.

## Source checks

Cinemeta is a third-party metadata service. Movie queries do not require an account or API key. A fallback lookup sends the movie title to Cinemeta. Keep Mirror session credentials out of these requests.

| Check | Expected behavior |
| --- | --- |
| The Matrix (1999) | Search may return only a name, releaseInfo and IMDb ID. Fetch metadata for tt0133093 to obtain the score. |
| Dune (1984) and Dune (2021) | Each release must resolve to its own IMDb ID. Omit uncertain results. |
| Provider supplies an explicit IMDb score | Show it once, alongside title metadata, without waiting for enrichment. |
| Only an age certificate or an invalid score is present | Keep the certificate distinct. No zero placeholder or fabricated rating. |
| Quickly change genres while a request is pending | Only the most recent selection can update the visible results. |
| One ranking feed fails | Keep usable results from the other feed. |
| No catalog match | Keep the preview accessible and allow the viewer to return to the same row. |
| Offline or slow metadata service | Ordinary browsing and playback remain available. |

Use fixed fixtures for automated tests. Live popularity order, release availability and ratings change over time.
