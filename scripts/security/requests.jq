# One line for each request in endpoints.json: as input for curl, and as a request of ZAP's `requestor` job.
.[]
| (.endpoint | split(" ")[0] | if . == "ANY" then "GET" else . end) as $method
| ($api + .url) as $url
| ((.headers // [])
   + (if .session then ["Authorization: Bearer " + env.SESSION] else [] end)
   + (if .body then ["Content-Type: application/json"] else [] end)) as $headers
| (if .body then {data: (.body | tojson)} else {} end) as $data
| {
    method: $method,
    path: (.url | sub("[?].*"; "")),
    expect,
    # A string in a curl config has the escapes of JSON. The api sends HSTS only when it was asked over https.
    curl: (
      ["request = \($method | tojson)", "url = \($url | tojson)"]
      + ($headers + ["X-Forwarded-Proto: https"] | map("header = \(tojson)"))
      + ($data | map("data = \(tojson)"))
      | join("\n")
    ),
    zap: ({name: .endpoint, method: $method, url: $url, headers: $headers, responseCode: .expect} + $data)
  }
