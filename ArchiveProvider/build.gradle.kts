// Version du plugin : incrémente-la à chaque modification
// pour que CloudStream propose la mise à jour.
version = 1

cloudstream {
    language = "fr"
    description = "Films, dessins animés et séries libres de droits depuis Internet Archive"
    authors = listOf("TonPseudo")

    /**
     * Statut du plugin :
     * 0 = hors service, 1 = OK, 2 = lent, 3 = bêta
     */
    status = 1

    tvTypes = listOf(
        "Movie",
        "TvSeries",
        "Cartoon",
    )

    iconUrl = "https://www.google.com/s2/favicons?domain=archive.org&sz=%size%"
}
