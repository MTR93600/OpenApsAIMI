package app.aaps.pump.omnipod.o5ctl.store

/** An [O5RegistrationVault] in memory. [unreadable] makes every read fail; [refuseWrites] every write. */
class FakeVault(var stored: String? = null) : O5RegistrationVault {

    var unreadable = false
    var refuseWrites = false
    val writes = mutableListOf<String>()

    override fun read(): O5VaultRead = when {
        unreadable     -> O5VaultRead.Unreadable("locked")
        stored == null -> O5VaultRead.Empty
        else           -> O5VaultRead.Loaded(stored!!)
    }

    override fun write(value: String): Boolean {
        if (refuseWrites) return false
        writes += value
        stored = value
        return true
    }
}
