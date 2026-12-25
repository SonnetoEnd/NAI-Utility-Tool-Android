# Fixed protocol. No app data is ever evaluated as shell input.
PATH=/system/bin
export PATH
[ "$(id -u)" = 0 ] || exit 1
features=$(cmd display help 2>/dev/null)
case "$features" in
    *power-off*power-reset*|*power-reset*power-off*) ;;
    *) echo unsupported; exit 2 ;;
esac
echo ready
IFS= read -r -t 10 request && [ "$request" = off ] || exit 0
restore() {
    trap - EXIT HUP TERM INT
    timeout 3 cmd display power-reset 0 >/dev/null 2>&1 ||
        timeout 3 cmd display power-reset 0 >/dev/null 2>&1
}
trap 'restore' EXIT
trap 'exit 0' HUP TERM INT
timeout 3 cmd display power-off 0 >/dev/null 2>&1 || { echo failed; exit 3; }
echo dark
while IFS= read -r -t 8 request && [ "$request" = hold ]; do
    echo held
done
restore && echo restored
