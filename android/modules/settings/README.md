# Settings — README

Typed settings persistence + access to the shared model registry.

The module saves the eighteen plain settings keys to one properties file; the API key reference is kept by the Keystore port and never written into that file. A save writes a temp file in the same folder and moves it over the live file in one step, so a failed save keeps the previous file, and a failure of the credential-reference step puts the previous file and the previous reference back.

Built, unit-tested, not tried on a phone (ADR-050): the registry holds a label, a rating and an offer for each speech model, read here through `ModelCatalog`, which also offers the offered models. The chosen model stays in the existing `model_size` key.

Built, unit-tested, not tried on a phone: `ModelInfo` carries `credit`, the model's name and maker from the registry (for example "Parakeet TDT 0.6B v3 by NVIDIA"), passed on unchanged so the first run and the settings section can show it under the label.

Full module card: `AGENTS.md` in this folder.
