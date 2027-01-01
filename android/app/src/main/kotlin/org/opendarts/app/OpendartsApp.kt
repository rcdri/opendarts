package org.opendarts.app

import android.app.Application

/** Holds everything that lives as long as the app does. */
class OpendartsApp : Application() {
    lateinit var model: Model; private set
    override fun onCreate() { super.onCreate(); model = Model(this) }
}

class Model(app: Application) {
    val store = Store(app.filesDir)
    val caller = Caller(app)
    val live = Live(store) { caller.say(it) }
    val rooms = Rooms(app, store, live)
    val scorer = Scorer(app, live, rooms)
    init { live.start() }
}
