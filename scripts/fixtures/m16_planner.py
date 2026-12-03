#!/usr/bin/env python3
"""SIMULATION ONLY: emit exact planner TextDelta output through the actual Codex adapter."""
import codex_app_server as peer

original = peer.run_turn


def run_turn(prompt):
    marker = "[m16:planner-json]\n"
    if marker not in prompt:
        return original(prompt)
    peer.notice("turn/started", turn=peer.turn("inProgress"))
    # The test controls these bytes. No model, network call or worktree edit occurs here.
    peer.message(prompt.split(marker, 1)[1])
    peer.finish()


peer.run_turn = run_turn
if __name__ == "__main__":
    peer.main()
