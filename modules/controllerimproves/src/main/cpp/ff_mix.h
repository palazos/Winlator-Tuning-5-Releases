#pragma once

#include <linux/input.h>

/* Force feedback for the module's fakeinput.
 * A 10 ms tick mixes the playing effects into the two motors.
 * Wine XInput uploads a rumble and often never writes EV_FF, so an upload
 * with a level starts the effect. Play still starts one that is waiting.
 * A second play of an effect that is already running does not restart it. */

void ff_upload(int slot, struct ff_effect *effect);
void ff_erase(int slot, int id);
void ff_event(int slot, int code, int value);
