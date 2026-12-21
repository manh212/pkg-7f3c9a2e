# Native Assistant tools

The Assistant can select installed Casio, Launcher and keyboard capabilities from natural Vietnamese requests. A calculator name or launch command is not required. Plain mathematical expressions are evaluated locally before the AI tier without requiring the optional calculator; scientific and advanced structured requests can be planned with the configured Assistant model.

## Protocol

Host API 17 exports `PluginToolProvider`. Each supported module publishes a JSON catalog and accepts a tool ID, a JSON argument object and one asynchronous completion callback. The host discovers providers only for installed modules, refreshes them by installed version, and rechecks availability immediately before execution.

Planner replies can use `tool` with `tool` and `arguments`, including inside `steps`. Exact argument values `$result`, `$result.text` and `$result.value` reference the preceding successful tool result. Failed results cannot become input to subsequent steps. Results contain status, message and typed data. Large results retain complete data in the session and expose a bounded preview; `results/read` reads named results in parts. The planner must not present a preview as a complete list.

Each new goal clears the previous result store. Cancellation invalidates callbacks, closes an Assistant-owned recognition session and cancels pending extraction and translation. Results arriving after cancellation cannot advance a task. A failed tool stops the remaining sequence; the planner repairs only unfinished work, with bounded recovery before asking for more information.

Native tools use the existing important-action confirmation preference. Missing information still requires a question. System permission dialogs and manual file selection remain system/user interactions, and opening them is not completion.

## Capabilities

- Basic arithmetic preserves exact intermediate fractions, operation precedence, parentheses, negative numbers and decimals. Only nonterminating final decimals are rounded and announced as approximate.
- Casio exposes scientific expressions, all 17 existing advanced modes, solving, result conversions and calculation memory. The provider reuses the same calculation classes as the UI.
- Launcher exposes the actual page, folder, application, widget and settings state. Mutations run in the Launcher process and return the resulting state. Android widgets from other apps remain outside the launcher's existing capabilities.
- Vietnamese keyboard settings are discovered from the existing preference definitions with choice and range validation. Shortcuts use the same storage/controller as the keyboard. File-based sounds and detailed configuration use their existing settings screens.
- Braille tools inspect and operate existing settings controls, preserving their callbacks and validation. Complex table, gesture, sound and calibration editors remain available through the existing interface.
- Recognition sessions return actual successful recognition or a saved photo location. Guidance and download progress do not become recognized text. Full OCR text is passed to the Assistant even when spoken output is shortened.
- The application documents support listing, reading, extraction, translation and creating a new document. Translation is split at the service limit instead of silently discarding the tail.
- Custom accessibility actions are exposed to the planner with their current IDs and labels and revalidated before execution.

## Validation

Relevant CI coverage includes natural expression routing, typed result references, rejection of failed dependencies and unavailable tools, batched tool execution, cancellation, completion evidence and custom action validation. Data CI exercises every Casio advanced-mode example and scientific expressions before packaging. Existing related Assistant, Launcher and keyboard tests remain selected by their workflows. Camera quality, system dialogs, Braille calibration and real device focus require owner testing on the published dev build.
