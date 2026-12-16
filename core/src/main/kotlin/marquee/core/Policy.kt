package marquee.core

/**
 * What a title's genres are and who may see it: the desktop's content
 * policy. Maturity levels: 0 Kids, 1 Family, 2 Teen, 3 Adult.
 * Ported from marquee-roku `components/lib/Policy.brs`.
 */
object Policy {
    const val KIDS = 0
    const val FAMILY = 1
    const val TEEN = 2
    const val ADULT = 3

    fun unique(genres: List<String>): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (raw in genres) {
            val g = raw.trim()
            if (g.isNotEmpty() && seen.add(g.lowercase())) out.add(g)
        }
        return out
    }

    private val yearSuffix = Regex("\\s*\\(\\d{4}\\)\\s*$")

    /** Year suffix and possessives gone, every other non-alphanumeric run one space, lowercased. */
    fun lookupKey(title: String): String =
        Text.norm(yearSuffix.replace(title, "").replace("'", "").replace("\u2019", ""))

    private val tvGenres: Map<String, List<String>> = mapOf(
        "american godfathers the five families" to listOf("Documentary", "Crime"),
        "ancient aliens" to listOf("Documentary", "History"),
        "bill nye the science guy" to listOf("Kids", "Family", "Documentary"),
        "bluey" to listOf("Kids", "Animation", "Family"),
        "bluey minisodes" to listOf("Kids", "Animation", "Family"),
        "captain planet and the planeteers" to listOf("Kids", "Animation", "Family", "Adventure"),
        "fallout" to listOf("Drama", "Action", "Science Fiction"),
        "fosters home for imaginary friends" to listOf("Kids", "Animation", "Comedy", "Family"),
        "game of thrones" to listOf("Drama", "Fantasy"),
        "hey arnold" to listOf("Kids", "Animation", "Comedy", "Family"),
        "holy marvels with dennis quaid" to listOf("Documentary", "History"),
        "hunting hitler" to listOf("Documentary", "History"),
        "joe pera talks with you" to listOf("Comedy"),
        "king of the hill" to listOf("Animation", "Comedy"),
        "outlander" to listOf("Drama", "Romance"),
        "secrets declassified with david duchovny" to listOf("Documentary", "History"),
        "seinfeld" to listOf("Comedy"),
        "star trek deep space nine" to listOf("Science Fiction", "Adventure", "Drama"),
        "star trek the next generation" to listOf("Science Fiction", "Adventure", "Drama"),
        "star trek the original series" to listOf("Science Fiction", "Adventure", "Drama"),
        "the magic school bus" to listOf("Kids", "Animation", "Family", "Documentary"),
        "the office us" to listOf("Comedy"),
        "the simpsons" to listOf("Animation", "Comedy"),
        "the why files" to listOf("Documentary", "Mystery"),
        "the x files" to listOf("Drama", "Mystery", "Science Fiction"),
        "tuttle twins" to listOf("Kids", "Animation", "Family"),
    )

    fun offlineTvGenres(showTitle: String): List<String> {
        val key = lookupKey(showTitle)
        tvGenres[key]?.let { return it }
        val inferred = ArrayList<String>()
        if (key.contains("star trek")) { inferred += "Science Fiction"; inferred += "Adventure" }
        if (listOf("science", "history", "ancient", "declassified", "files").any { key.contains(it) }) inferred += "Documentary"
        if (listOf("school", "kids").any { key.contains(it) }) { inferred += "Kids"; inferred += "Family" }
        if (key.contains("animated")) inferred += "Animation"
        return unique(inferred)
    }

    private val movieLists: List<Pair<String, Regex>> = listOf(
        "Animation" to "abominable|aladdin|alvin and the chipmunks|bambi|beauty and the beast|bee movie|big hero 6|boss baby|brave|bug s life|cars|castle in the sky|cinderella|coco|croods|despicable me|dumbo|elemental|encanto|emperor s new groove|fantastic mr fox|finding dory|finding nemo|frozen|ice age|incredibles|inside out|iron giant|jungle book|klaus|kung fu panda|lion king|lilo stitch|little mermaid|luca|madagascar|megamind|minions|mitchells vs the machines|moana|monsters inc|monsters university|monsters vs aliens|my neighbor totoro|onward|over the hedge|penguins of madagascar|princess mononoke|puss in boots|ralph breaks the internet|ratatouille|rise of the guardians|shrek|soul|spirited away|spirit stallion|tangled|the bad guys|the wild robot|toy story|treasure planet|trolls|turbo|turning red|up|wall e|wallace gromit|wreck it ralph|zootopia",
        "Adventure" to "alice in wonderland|aliens in the attic|borrowers|castle in the sky|chronicles of narnia|duma|escape from|explorers|goonies|gulliver|honey i shrunk|how to train your dragon|hugo|indian in the cupboard|jumanji|mighty joe young|nim s island|neverending story|oz the great|pagemaster|peter pan|princess bride|rocketeer|spy kids|stardust|swiss family robinson|the water horse|treasure planet|zathura",
        "Comedy" to "alvin and the chipmunks|baby s day out|bean|bee movie|charlie and the chocolate factory|dennis the menace|despicable me|elf|freaky friday|game plan|home alone|honey i|jingle all the way|little rascals|major payne|matilda|minions|mousehunt|mr bean|mrs doubtfire|paddington|problem child|richie rich|school of rock|shrek|tooth fairy",
        "Fantasy" to "alice in wonderland|casper|chronicles of narnia|enchanted|hocus pocus|hook|how the grinch|indian in the cupboard|lemony snicket|neverending story|oz the great|pagemaster|peter pan|princess bride|santa clause|spiderwick|stardust|tooth fairy|wizard of oz",
        "Science Fiction" to "aliens in the attic|escape from planet earth|e t|explorers|iron giant|megamind|monsters vs aliens|treasure planet|wall e|zathura",
        "Sports" to "cars|game plan|hoosiers|little giants|sandlot|space jam|turbo",
        "Music" to "aladdin|beauty and the beast|coco|encanto|frozen|lion king|mary poppins|moana|music man|little mermaid|sound of music|trolls",
        "Holiday" to "christmas|elf|frozen|grinch|home alone|it s a wonderful life|jingle all the way|klaus|santa clause",
        "Drama" to "a little princess|children of heaven|free willy|jack|old yeller|secondhand lions|sound of music|wonder",
    ).map { (g, alternation) -> g to Regex(alternation) }

    fun offlineMovieGenres(movieTitle: String): List<String> {
        val key = lookupKey(movieTitle)
        return unique(movieLists.filter { it.second.containsMatchIn(key) }.map { it.first })
    }

    private val knownFolderGenres = setOf(
        "action", "adventure", "animation", "anime", "biography", "comedy", "crime", "documentary", "drama",
        "family", "fantasy", "film noir", "history", "horror", "kids", "holiday", "music", "musical", "mystery",
        "romance", "sci-fi", "science fiction", "sport", "sports", "suspense", "thriller", "war", "western",
    )

    /** A known genre folder name, capitalized per word (a hyphen starts a word); "" otherwise. */
    fun folderGenre(folder: String?): String {
        if (folder.isNullOrEmpty()) return ""
        val low = folder.trim().lowercase()
        if (low !in knownFolderGenres) return ""
        val out = StringBuilder()
        var start = true
        for (ch in low) {
            out.append(if (start) ch.uppercaseChar() else ch)
            start = ch == ' ' || ch == '-'
        }
        return out.toString()
    }

    fun localGenres(kind: Kind, title: String, folder: String?): List<String> {
        val genres = ArrayList<String>()
        folderGenre(folder).takeIf { it.isNotEmpty() }?.let { genres += it }
        genres += if (kind == Kind.SHOW) offlineTvGenres(title) else offlineMovieGenres(title)
        return unique(genres)
    }

    /** Remote genres replace local ones, unless they are only generic family labels. */
    fun displayGenres(local: List<String>, remote: List<String>?): List<String> {
        if (remote.isNullOrEmpty()) return local
        val r = unique(remote)
        val allGeneric = r.isNotEmpty() && r.all { it.lowercase() in setOf("family", "kids", "kids & family", "children") }
        if (allGeneric && local.isNotEmpty()) return unique(r + local)
        return r
    }

    /**
     * The US certification decides; NR and Unrated are Adult unless the genres
     * say family; an empty or foreign certification falls back to the genres.
     * The "Educational" folder never reaches Kids.
     */
    fun maturity(certification: String?, genres: List<String>, folder: String?): Int {
        var level = maturityOf(certification, genres)
        if (folder != null && folder.lowercase() == "educational" && level < TEEN) level = TEEN
        return level
    }

    fun maturityOf(certification: String?, genres: List<String>): Int {
        val set = genres.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val hasFamily = "family" in set || "kids & family" in set || "children" in set
        val hasKids = "kids" in set || "children" in set || "preschool" in set
        val hasAnimation = "animation" in set || "animated" in set
        val hasMature = "horror" in set || "crime" in set || "thriller" in set || "war" in set
        val kidsSignal = hasKids || (hasFamily && hasAnimation)
        val cert = certification?.trim()?.uppercase()?.replace("RATED ", "") ?: ""
        if (cert.isNotEmpty()) {
            return when (cert) {
                "TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "G" -> KIDS
                "PG", "TV-PG" -> if (kidsSignal) KIDS else if (hasFamily || hasAnimation) FAMILY else TEEN
                "PG-13", "TV-14" -> TEEN
                "R", "NC-17", "TV-MA" -> ADULT
                else -> if (kidsSignal) KIDS else if (hasFamily) FAMILY else ADULT
            }
        }
        if (set.isEmpty()) return ADULT
        if (kidsSignal) return KIDS
        if (hasFamily) return FAMILY
        if (hasMature) return ADULT
        return TEEN
    }

    /** Adult sees everything; Kids sees up to Family; Family and Teen up to their own level. */
    fun allows(profileMaturity: Int, itemMaturity: Int): Boolean {
        if (profileMaturity >= ADULT) return true
        val ceiling = if (profileMaturity <= KIDS) FAMILY else profileMaturity
        return itemMaturity <= ceiling
    }

    /** The stricter of the app's own level and a server's (-1: none). */
    fun stricter(level: Int, serverLevel: Int): Int = if (serverLevel > level) serverLevel else level
}

enum class Kind { MOVIE, SHOW, EPISODE }
