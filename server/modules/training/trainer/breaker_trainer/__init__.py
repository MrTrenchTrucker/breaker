"""The per-user wake-phrase trainer (ADR-057, proposed).

Started by the trainer runner with the arguments `<trainer> <input-folder> <output-file>`. Everything in this
package except `icefall_steps` uses the standard library only, so its checks are tested
without torch; `icefall_steps` holds the torch, k2 and lhotse work and is imported only
when a real job runs.
"""
