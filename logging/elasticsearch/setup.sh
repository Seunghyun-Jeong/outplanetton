#!/bin/sh
# Elasticsearch가 뜬 뒤 한 번 돌고 끝난다. 모두 덮어쓰기라 다시 돌려도 결과가 같다
set -eu

send() {
    method=$1
    path=$2
    shift 2
    curl -sS --fail-with-body -u "elastic:$ELASTIC_PASSWORD" -H 'Content-Type: application/json' \
        -X "$method" "http://elasticsearch:9200$path" "$@"
    echo
}

send POST /_security/user/kibana_system/_password -d "{\"password\":\"$KIBANA_PASSWORD\"}"
send PUT /_security/role/logstash_writer -d @/setup/logstash-role.json
send PUT /_security/user/logstash_writer -d "{\"password\":\"$LOGSTASH_PASSWORD\",\"roles\":[\"logstash_writer\"]}"
send PUT /_index_template/logs-sns -d @/setup/index-template.json
