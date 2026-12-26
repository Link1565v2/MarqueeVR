package app.stormlight.desktop

import app.stormlight.AppModel

// The keys themselves are the shared VrKeyboard (ui); these take a PC keyboard's typing into search.
fun type(model: AppModel, text: String) = model.search(model.browse.value.query + text)

fun erase(model: AppModel) = model.search(model.browse.value.query.dropLast(1))
