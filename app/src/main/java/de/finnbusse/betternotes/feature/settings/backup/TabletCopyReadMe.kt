package de.finnbusse.betternotes.feature.settings.backup

/** The text file next to the archives. Both languages: whoever finds it may not have the app any more. */
internal object TabletCopyReadMe {
    val TEXT = """
        BetterNotes: Kopie deiner Hefte
        ===============================

        In diesem Ordner liegt eine Kopie aller Hefte aus der App BetterNotes. Die App legt sie
        selbst an und hält sie aktuell. Sie bleibt hier, auch wenn die App gelöscht wird oder ihr
        Speicher geleert wird.

        So bekommst du deine Hefte zurück:
        1. Installiere BetterNotes und öffne die App.
        2. Tippe in der leeren Bibliothek auf "Hefte aus einer früheren Installation zurückholen".
           (Oder: Einstellungen > Daten > Kopie auf diesem Tablet.)
        3. Wähle den Ordner Dokumente/BetterNotes und bestätige.

        Du kannst den ganzen Ordner auch auf einen Computer oder ein anderes Tablet kopieren und
        dort genauso zurückholen.

        Bitte benenne hier nichts um und lösche nichts, solange du die Kopie brauchst. Die Kopie
        hilft nicht, wenn das Tablet verloren geht oder kaputt ist: Dafür gibt es in den
        Einstellungen die Sicherung in einen Ordner oder auf einen Server. Wer Dateien auf diesem
        Tablet öffnen kann, kann auch diese Kopie lesen.


        BetterNotes: a copy of your notebooks
        =====================================

        This folder holds a copy of all notebooks of the app BetterNotes. The app makes it and
        keeps it up to date. It stays here even if the app is uninstalled or its storage is
        cleared.

        How to get your notebooks back:
        1. Install BetterNotes and open it.
        2. In the empty library, tap "Bring back notebooks from an earlier installation".
           (Or: Settings > Data > Copy on this tablet.)
        3. Choose the folder Documents/BetterNotes and confirm.

        You can also copy the whole folder to a computer or another tablet and bring the
        notebooks back there in the same way.

        Please do not rename or delete anything here while you need the copy. It does not help if
        the tablet is lost or broken: for that, the settings offer a backup to a folder or to a
        server. Anyone who can open files on this tablet can read this copy, too.
    """.trimIndent().replace("\n", "\r\n") + "\r\n"
}
