#pragma once

#include <linux/input.h>

/* Linux force feedback for the module's fakeinput.
 * Upload stores an effect. Play starts it. Stop and erase end it.
 * A 10 ms tick mixes the playing effects into the two motors. */

void ff_upload(int slot, struct ff_effect *effect);
void ff_erase(int slot, int id);
void ff_event(int slot, int code, int value);
