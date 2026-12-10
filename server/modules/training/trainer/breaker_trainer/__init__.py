"""The per-user wake-phrase trainer (ADR-057, proposed).

Run by the training service as `<trainer> <input-folder> <output-file>`. Everything in this
package except `icefall_steps` uses the standard library only, so its checks are tested
without torch; `icefall_steps` holds the torch, k2 and lhotse work and is imported only
when a real job runs.
"""
