# Reads the raw headers of one answer and names the protections that it lacks. ZAP doesn't look for most of them in JSON.
def required: {
  "x-content-type-options": "^nosniff$",
  "x-frame-options": "^DENY$",
  "content-security-policy": "^default-src 'none'",
  "referrer-policy": "^no-referrer$",
  "strict-transport-security": "^max-age=[1-9]",
  "cache-control": "no-store|private"
};

[inputs | rtrimstr("\r") | select(. != "")]
| (.[0] | split(" ")[1]) as $status
| if $status != $expect then error("\($method) \($path) answered \($status) instead of \($expect)") else . end
| (.[1:] | map(capture("^(?<key>[^:]+): *(?<value>.*)$") | .key |= ascii_downcase) | from_entries) as $headers
| required | to_entries[]
| . as {key: $name, value: $pattern}
| select($headers[$name] // "" | test($pattern) | not)
| {id: "missing-header:\($name)", risk: "Low", name: "Answer without \($name)", $method, $path}
