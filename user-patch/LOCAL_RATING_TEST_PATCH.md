# Local DriverRating UI test patch

This project copy contains one local-only test patch in:

- `decoded/smali_classes2/om/j.smali`

Behavior:

- The app still sends the real `GET DriverRating` request to the real server.
- After the server response reaches the client, but before JSON parsing, only the `TOTAL_RANG` object's `Value` is rewritten to `0.99` locally.
- The same object's `Description` is rewritten to `เรตติ้ง [LOCAL TEST]` as a visible test marker.
- No request field, token, signature, database value, or server-side rating is changed.
- Every fresh DriverRating fetch applies the local test rewrite again, so refreshing/reopening the rating page continues to show the test value while this patched client is used.

Original pre-patch smali is kept as:
`decoded/smali_classes2/om/j.smali.bak_local_test`
