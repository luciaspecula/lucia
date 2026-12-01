package com.openminis.app.embed

import org.json.JSONObject
import java.io.File
import java.text.Normalizer

/**
 * Минимальный WordPiece-токенизатор для BERT-подобных моделей эмбеддингов.
 *
 * Читает vocab из tokenizer.json (HuggingFace). Не претендует на полную
 * совместимость с tokenizers: только lower-case + strip accents + wordpiece,
 * чего достаточно для поисковых эмбеддингов. Для другой архитектуры
 * кладётся свой tokenizer.json и, если нужно, свой движок.
 */
class SimpleWordPieceTokenizer(tokenizerFile: File) {

    private val vocab: Map<String, Int>
    private val unk: Int
    private val cls: Int
    private val sep: Int
    private val pad: Int
    val hiddenSizeHint: Int = 384

    init {
        val root = JSONObject(tokenizerFile.readText())
        val model = root.optJSONObject("model") ?: JSONObject()
        val v = model.optJSONObject("vocab") ?: JSONObject()
        val map = HashMap<String, Int>(v.length())
        v.keys().forEach { map[it] = v.getInt(it) }
        vocab = map
        unk = vocab["[UNK]"] ?: 100
        cls = vocab["[CLS]"] ?: 101
        sep = vocab["[SEP]"] ?: 102
        pad = vocab["[PAD]"] ?: 0
    }

    fun encode(text: String, maxLen: Int): LongArray {
        val normalized = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
        val words = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
        val ids = mutableListOf(cls.toLong())
        for (w in words) {
            if (ids.size >= maxLen - 1) break
            ids.addAll(wordpiece(w, maxLen - 1 - ids.size))
        }
        ids.add(sep.toLong())
        return ids.toLongArray()
    }

    private fun wordpiece(word: String, budget: Int): List<Long> {
        if (word.length > 100) return listOf(unk.toLong())
        val out = mutableListOf<Long>()
        var start = 0
        while (start < word.length && out.size < budget) {
            var end = word.length
            var cur: Int? = null
            while (start < end) {
                val piece = (if (start > 0) "##" else "") + word.substring(start, end)
                val id = vocab[piece]
                if (id != null) { cur = id; break }
                end--
            }
            if (cur == null) { out.add(unk.toLong()); break }
            out.add(cur.toLong())
            start = end
        }
        return out
    }

    fun paddingId(): Int = pad
}
