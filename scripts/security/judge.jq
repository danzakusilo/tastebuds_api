# Puts all findings (one JSON object per line) next to accepted-findings.json. `on` is the endpoint, or method and path when
# the path belongs to none.
def pattern: "^" + (split(" ") | (if .[0] == "ANY" then "[A-Z]+" else .[0] end) + " " + (.[1] | gsub("[.]"; "[.]") | gsub("\\{[^/}]+\\}"; "[^/]+"))) + "$";

def accepts($finding): .id == $finding.id and (.on == null or .on == $finding.on);

($listed[0] | map(.endpoint) | unique) as $endpoints
| [$accepted[0][] | {id: .ids[], on, reason}] as $accepted
| ([inputs
    | "\(.method) \(.path)" as $request
    | {id, risk, name, on: (first($endpoints[] | select(pattern as $pattern | $request | test($pattern))) // $request)}]
   | unique
   | map(. as $finding | . + {accepted: (first($accepted[] | select(accepts($finding)) | .reason) // null)})) as $findings
| {
    findings: $findings,
    refused: ($findings | map(select(.risk != "Informational" and .accepted == null))),
    unused: ($accepted | map(. as $entry | select($findings | any(. as $finding | $entry | accepts($finding)) | not)))
  }
