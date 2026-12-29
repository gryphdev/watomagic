# Integración upstream (rama `integration/upstream-align`)

## Contexto

- Fork de Atomatic: package `com.parishod.watomagic`, applicationId `com.parishod.watomagic`, carpeta física `app/src/main/java/com/parishod/watomatic/` (se mantiene por historia).
- Base: `main` @ `7d784ab8`; upstream `e9a64164`; fork point `ead8f7e9`.
- Integración por **cherry-pick selectivo** (un commit por cambio upstream, sin squash), con `git cherry-pick -x`.
- Rama **local**: no se pushea.

## Regla de filtrado

- Incluido: apps de mensajería (Messenger/Telegram), LinkedIn experimental, editor de respuestas, BYOK / OtherAi multi-proveedor, notificaciones, deeplinks, tests/CI, fixes.
- Excluido: billing / IAP / planes / upgrade / premium / SKU / entitlement, cuota de "atoms", y **toda** la cadena de login (Credential Manager, email-link, intent-filters de login).

## Decisiones destacadas

| Tema | Decisión | Motivo |
|---|---|---|
| LinkedIn #506 (`55e08c68`) | Incluido completo | App experimental + diálogo de apps |
| OtherAi / BYOK (#507) | Incluido | IA con API key propia, sin suscripción |
| Atomatic hosted AI (`a7e21ab8`, `dd60045b`, `879003a9`, `c9eb4343`, `e3908991`, `c22c48ba`, `83ac7d93`, `205139a0`, `b21efdb5`) | Excluido | Requiere login Firebase + atoms (pago) |
| Login (`7d4221e4`, `42e23f32`, `ec5479e0`, `a3fea972`, `ef7c0b39`) | Excluido | Decisión de producto |
| Notificación de cuota (`c1c9ab60`, `266ef2ef`, `7c043130`) | Excluido | Feature de suscripción |
| `bcd3bc15` / `d19cbbf0` | Incluido parcial (`utils/UnsavedChangesDialog.kt` + editor + OtherAi) | La parte de `SubscriptionInfoActivity` no existe en el fork |
| `8266b786` | Excluido (solo se reutilizan 4 strings `unsaved_*`) | Pantalla paga |
| `4cafbfef` (1.36), `b79d6252`, tests/CI ya presentes | No-op / equivalente ya en `main` | Evitar duplicados |

## Invariantes que no se deben romper

- **BotJS**: `BotJsReplyProvider`, claves `KEY_BOT_JS_*`, prioridad en `ReplyProviderFactory`, adjuntos multi-tipo; ejecuciones serializadas por chat con `KeyedSerialExecutor` sobre un pool acotado de 4 hilos.
- **Deduplicación**: `NotificationDeduplicator` en `NotificationService`, ejecutado tras `canReply`/`shouldReply` y antes de `sendReply`; filtra reposts idénticos (misma key y cuerpo en 10 s).
- **Orden del flujo**: `canReply` → `shouldReply` → dedup → `sendReply`, dentro del executor.
- **`NotificationReplyDecider`**: sin piso artificial de 10 s; solo aplica `autoReplyDelay` del usuario. Los grupos se dejan pasar; el toggle se aplica en `decideReplyAction` para que bot.js siga observando `ignored_reason=group`.

## Verificación

```bash
JAVA_HOME=$HOME/toolchain/jdk ./gradlew :app:compileDefaultDebugKotlin :app:compileGooglePlayDebugKotlin \
  -Pandroid.aapt2FromMavenOverride=/tmp/aapt2-wrap-exec/aapt2 --offline --no-daemon
JAVA_HOME=$HOME/toolchain/jdk ./gradlew :app:testDefaultDebugUnitTest \
  -Pandroid.aapt2FromMavenOverride=/tmp/aapt2-wrap-exec/aapt2 --offline --no-daemon
```

- Nota del contenedor: aapt2 solo es x86_64; en host aarch64 hace falta el wrapper `/tmp/aapt2-wrap-exec/aapt2` (ver `docs/` o pedirlo al entorno).

## Pendiente / futuro

- Revisar restos cosméticos: `Constants.EnabledAppsDisplayType` y `ModelSelectAdapter` sin uso; `watomagic_subreddit_url` apuntando a `reddit.com/r/watomatic`; receiver duplicado comentado en el manifest.
- `local.properties` con `sdk.dir` es local y está gitignored.

## Sync con upstream (merge marcador)

- Fecha: 2026-12-02
- Tag de referencia: `upstream-sync-2026-12-02` → `e9a64164` (tip de `adeekshith/watomatic` main).
- Se hizo `git merge -s ours upstream-sync-2026-12-02`: el commit de merge **no aporta contenido** (árbol idéntico al de `main`); solo registra a upstream como ancestro para que el fork figure "0 commits behind" en GitHub.

### Consecuencias

- Todos los commits de upstream hasta `e9a64164` quedan **considerados mergeados**, aunque su contenido no se haya aplicado.
- Un futuro `git merge upstream/main` **no** volverá a ofrecer esos commits: para tomar una feature pendiente hay que hacer **cherry-pick explícito**.
- La auditoría de lo no aplicado se hace contra el tag, no contra `upstream/main`:

```bash
git log --cherry-pick --right-only --no-merges main...upstream-sync-2026-12-02
```
