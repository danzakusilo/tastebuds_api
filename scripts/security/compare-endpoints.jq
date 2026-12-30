# Compares the endpoints that Spring logged at start-up (raw lines) with $listed. Fails on a difference, and on a line that
# it can't read, so that a new kind of endpoint isn't overlooked.
def is_no_endpoint: . == "" or test("^\t[\\w.$]+:$") or test("^'(beanName|resource)HandlerMapping' ");
def endpoints:
  (capture("^\t\\{(?<methods>[^\\[]*)\\[(?<paths>[^\\]]+)\\]") // error("can't read this line about endpoints: \(.)"))
  | (.methods | gsub(" "; "") | if . == "" then "ANY" else . end | split("||")[]) as $method
  | $method + " " + (.paths | split(" || ")[]);

([inputs | select(is_no_endpoint | not) | endpoints] | unique) as $real
| ($listed[0] | map(.endpoint) | unique) as $named
| if ($real | length) == 0 then error("the log names no endpoints") else . end
| ($real - $named | map("The service has \(.), but endpoints.json doesn't."))
  + ($named - $real | map("endpoints.json has \(.), but the service doesn't."))
| if . == [] then "\($real | length) endpoints, all listed" else error(join("\n")) end
