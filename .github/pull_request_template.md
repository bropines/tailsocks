## Summary

<!-- What changed and why? Link related issues, e.g. Fixes #123. -->

## Area affected

- [ ] Android UI / settings / Admin Console
- [ ] Tunnel mode: Proxy / VPN (TUN) / Root
- [ ] Go bridge (`appctr/`)
- [ ] Tailscale core submodule (`appctr/tailscale_src`, `tailsocks-core`)
- [ ] Native C/JNI (`app/src/main/jni/`)
- [ ] Documentation / translations

## Testing

<!-- List the commands and device/mode checks you ran. -->

- [ ] Unit tests pass (`./gradlew testDebugUnitTest`, and `cd appctr && go test ./...` if Go code changed)
- [ ] If `appctr/` or `appctr/tailscale_src` changed, rebuilt with `cd appctr && bash build.sh`
- [ ] If user-visible strings changed, updated both `values/` and `values-ru/`
- [ ] Checked that changes in one tunnel mode do not break Proxy mode

## Notes / screenshots

<!-- Optional screenshots (phone/TV, light/dark) or follow-up notes. -->
