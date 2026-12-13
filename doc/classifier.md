# Advertising classifier

Set the Jev API key in the application configuration:

```yaml
search:
  jev-api-key: "<TypeSafe API key>"
```

Without a key, the server logs an error and continues running with the classifier disabled.

The classifier runs in a separate thread after OpenSearch has initialized. It selects postings with no `classifiedAt`,
newest first, and processes at most 30 postings per second. An empty queue causes a ten-minute pause.
Postings still being imported, without a document, revision or creation time, become eligible when import completes.
Each pass traverses the queue with a cursor, so skipped or failed postings cannot block older work. Failures are
revisited in the next pass, again starting with the newest postings.

The message combines the indexed subject, HTML body and every link preview's title and description, with media titles
and text read from Neo4j attachments. Reading authoritative media avoids using stale text while OpenSearch is updated.
Jev receives this string in `state.message`, with the Noul question "Is `message` an advertising?" and model
`jev-latest`.
Messages shorter than seven characters receive probability zero without calling Jev.
The indexed document is accepted when its `revisionId` matches the posting; `viewPrincipal` is ignored.

Successful classification sets `advertising` to the probability in the range `0..1` and `classifiedAt` to the current
Unix timestamp in milliseconds. Content updates clear both properties. Results for a posting updated during
classification are discarded using a separate `classificationVersion` counter, incremented on every reset.
New postings start with version zero; existing postings without the property also use zero.
The classifier writes a result only if the selected version still matches. Scan timestamps keep their usual meaning.
Updating OpenSearch alone preserves classification; resets occur when stored posting or media data changes.
Recommendation queries require a non-null probability strictly below `0.95`.
Cached lists pick up this filter when regenerated through the existing cache lifecycle.

On HTTP 400 with `detail.error_type` set to `max_tokens_exceeded`, the client immediately resends a shorter message.
Each time, it keeps the first 80% of the current message by Unicode code point, rounding down and cutting back to
the last whitespace boundary when possible. If nothing would remain, the request fails. Shortening the message
does not count against the retry limit for transient failures.

Connection errors, timeouts, HTTP 408/429, and server errors trigger up to four retries after the initial request.
Retry delays grow exponentially from one second to a sixty-second cap, with jitter. `Retry-After` in seconds or
HTTP-date form sets a minimum delay and can exceed the cap. Permanent HTTP errors are reported without immediate
retries. Failed postings remain unclassified, and the worker backs off between failures before continuing.

API contract: [TypeSafe HTTP API](https://docs.typesafe.ai/api).
