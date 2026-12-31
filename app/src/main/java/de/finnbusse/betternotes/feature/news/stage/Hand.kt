package de.finnbusse.betternotes.feature.news.stage

import android.graphics.Path
import android.util.Log
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A line of handwriting that can be written: [text] with its baseline from ([x], [y]), letters of [size] (pt, as a font counts),
 * in [color] (0: ink of the pen). It knows where the tip of the pen is at every moment of it.
 */
class Writing(val text: String, val x: Float, val y: Float, val size: Float, val color: Int = 0, thick: Float = 1f) {
    /** One stroke of the pen: its line with a width at every point, and when in 0..1 the pen is there. */
    internal class Stroke(val x: FloatArray, val y: FloatArray, val width: FloatArray, val at: FloatArray) {
        val from get() = at.first()
        val to get() = at.last()

        /** All of it as one filled shape. */
        val whole: Path by lazy(LazyThreadSafetyMode.PUBLICATION) { Path().also { into(it, 1f) } }

        /** What is there of it at [upTo] goes into [path]. */
        fun into(path: Path, upTo: Float) {
            var last = x.size - 1
            while (last > 0 && at[last] > upTo) last--
            if (last == 0) return path.addCircle(x[0], y[0], width[0] / 2f, Path.Direction.CW)
            side(path, 0, last, 1f, true)
            side(path, last, 0, 1f, false)
            path.close()
        }

        /** One side of the line from point [a] to point [b] and round the end there. */
        private fun side(path: Path, a: Int, b: Int, sign: Float, begins: Boolean) {
            val step = if (b > a) 1 else -1
            var i = a
            while (true) {
                val before = if (i == a) i else i - step
                val after = if (i == b) i else i + step
                val dx = x[after] - x[before]
                val dy = y[after] - y[before]
                val n = hypot(dx, dy).coerceAtLeast(1e-4f)
                val r = width[i] / 2f * sign
                val nx = -dy / n * r
                val ny = dx / n * r
                if (i == a && begins) path.moveTo(x[i] + nx, y[i] + ny) else path.lineTo(x[i] + nx, y[i] + ny)
                if (i == b) {
                    // half a circle round the end, in the direction the line goes
                    for (k in 1..ROUND) {
                        val turn = PI.toFloat() * k / (ROUND + 1)
                        val c = cos(turn)
                        val s = sin(turn)
                        path.lineTo(x[i] + nx * c + dx / n * r * s, y[i] + ny * c + dy / n * r * s)
                    }
                    return
                }
                i += step
            }
        }
    }

    internal val strokes: List<Stroke>

    /** Where the line ends. */
    val end: Float

    init {
        val drawn = ArrayList<List<FloatArray>>()
        var pen = x
        for (c in text) {
            val letter = Letters[c]
            letter.strokes.forEach { drawn += smooth(it, pen, thick) }
            pen += letter.advance * size
        }
        end = pen
        // The time a stroke takes is its length; so does the way to the next one, and the pen lifts for it.
        var way = 0f
        val times = drawn.mapIndexed { i, p ->
            if (i > 0) {
                val from = drawn[i - 1].last()
                way += hypot(p[0][0] - from[0], p[0][1] - from[1]) + size * LIFT
            }
            FloatArray(p.size) { k ->
                if (k > 0) way += hypot(p[k][0] - p[k - 1][0], p[k][1] - p[k - 1][1])
                way
            }
        }
        strokes = drawn.mapIndexed { i, p ->
            Stroke(FloatArray(p.size) { p[it][0] }, FloatArray(p.size) { p[it][1] }, FloatArray(p.size) { p[it][2] }, FloatArray(p.size) { times[i][it] / max(way, 1e-3f) })
        }
    }

    /** A letter's rough line as a curve, at its place. */
    private fun smooth(line: FloatArray, left: Float, thick: Float): List<FloatArray> {
        val n = line.size / 3
        val p = List(n) { floatArrayOf(left + line[it * 3] * size, y + line[it * 3 + 1] * size, max(THIN, line[it * 3 + 2]) * size * thick) }
        if (n == 1) return listOf(p[0], floatArrayOf(p[0][0] + size * .01f, p[0][1] + size * .01f, p[0][2]))
        val out = ArrayList<FloatArray>(n * FINE)
        for (i in 0 until n - 1) {
            val a = p[max(0, i - 1)]
            val b = p[i]
            val c = p[i + 1]
            val d = p[min(n - 1, i + 2)]
            val pieces = ceil(hypot(c[0] - b[0], c[1] - b[1]) / (size * .012f)).toInt().coerceIn(1, FINE)
            for (k in 0 until pieces) {
                val u = k / pieces.toFloat()
                out += floatArrayOf(curve(a[0], b[0], c[0], d[0], u), curve(a[1], b[1], c[1], d[1], u), mix(b[2], c[2], u))
            }
        }
        out += p.last()
        return out
    }

    private fun curve(a: Float, b: Float, c: Float, d: Float, u: Float): Float =
        .5f * (2f * b + (c - a) * u + (2f * a - 5f * b + 4f * c - d) * u * u + (3f * b - a - 3f * c + d) * u * u * u)

    /** Where the pen is when [upTo] (0..1) of it is written: x, y and how far it is lifted, into [out]. */
    fun tip(upTo: Float, out: FloatArray) {
        out[2] = 0f
        var before: Stroke? = null
        for (s in strokes) {
            if (upTo < s.from) {
                val a = before ?: return put(s, 0, out)
                val u = (upTo - a.to) / (s.from - a.to)
                out[0] = mix(a.x.last(), s.x[0], u)
                out[1] = mix(a.y.last(), s.y[0], u)
                out[2] = size * .2f * sin(PI.toFloat() * u)
                return
            }
            if (upTo <= s.to) {
                var i = 1
                while (i < s.at.size - 1 && s.at[i] < upTo) i++
                val u = ((upTo - s.at[i - 1]) / (s.at[i] - s.at[i - 1]).coerceAtLeast(1e-6f)).coerceIn(0f, 1f)
                out[0] = mix(s.x[i - 1], s.x[i], u)
                out[1] = mix(s.y[i - 1], s.y[i], u)
                return
            }
            before = s
        }
        before?.let { put(it, it.x.size - 1, out) }
    }

    private fun put(s: Stroke, i: Int, out: FloatArray) {
        out[0] = s.x[i]
        out[1] = s.y[i]
    }

    companion object {
        private const val FINE = 5
        private const val ROUND = 4
        private const val THIN = .055f
        private const val LIFT = .06f

        /** Letters the hand can write. */
        fun knows(text: String): Boolean = text.all { Letters.has(it) }
    }
}

/**
 * The middle lines of the letters of Caveat (SIL Open Font License, `licenses/Caveat-OFL.txt`), as a pen would draw them.
 *
 * One line per letter: the letter, its width, then its strokes with a space before each. Numbers have two signs, or one where
 * they are small (widths, and every point after the first one, counted from the one before).
 */
internal object Letters {
    class Letter(val advance: Float, val strokes: List<FloatArray>)

    private const val BASE = 90
    private const val UNIT = 4f / 1000f
    private const val WIDTH = 2f / 1000f

    /** The digits: every sign from # to ~ that means nothing in a raw string. */
    private val digits = ('#'..'~').filter { it != '$' && it != '\\' }.joinToString("")

    private val letters: Map<Char, Letter> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        lines.trim('\n').lines().associate { it[0] to read(it.substring(1)) }
    }

    fun has(c: Char): Boolean = c in letters

    /** What the hand cannot write is a gap. `FilmsTest` fails for every line under this tag. */
    operator fun get(c: Char): Letter = letters[c] ?: letters.getValue(' ').also { Log.w("BnNews", "the hand cannot write $c") }

    private fun read(code: String): Letter {
        val parts = code.split(' ')
        return Letter(two(parts[0], 0) * UNIT, parts.drop(1).map(::stroke))
    }

    private fun stroke(code: String): FloatArray {
        val out = FloatArray((code.length - 2))
        var x = two(code, 0)
        var y = two(code, 2)
        var width = digits.indexOf(code[4])
        var at = 5
        var i = 0
        while (true) {
            out[i++] = x * UNIT
            out[i++] = y * UNIT
            out[i++] = width * WIDTH
            if (at >= code.length) return out
            x += digits.indexOf(code[at]) - BASE / 2
            y += digits.indexOf(code[at + 1]) - BASE / 2
            width = digits.indexOf(code[at + 2])
            at += 3
        }
    }

    private fun two(code: String, at: Int): Int = digits.indexOf(code[at]) * BASE + digits.indexOf(code[at + 1]) - BASE * BASE / 2

    private const val lines = """
 Qa
aR7 R=Pk:JN=JK=LH?OIBOIISIFRHBNH>LK>IM@HTBHXDJYCLXALXAKZBMZAMY@PYBUXCYQBZLAZKBXKBYIBWK@YMERQH
bR7 QvO:ANZDMZBMZBMYANX@NY@OX@MYAOYANY@NXBPZ@PZHOYKNYH QRPG@YQ<YK>XL>XK@YM@YN@YPBYU@SY>PZ?NY@KX@KXBJXDKVCIVBJUBKSAHS= QTPF9SO.SP+
cQ~ QwP=:TJ>RH?MI>IOBISDIVDKZBKXCMYDMZDOZCOYBQZBSZ@WU@ZQ@ZO>ZM>YK>XL>XJ8
dR, RCOAFNZHMYGMZFNZFNYFMZDOZCNZCNYGNXFQYBPZCOZGPZDQZBRYBRZ?RT? Q~P7HHM<HN>HQBIVDJYBKZBMXANYAOZBQYAWW@YQ<ZN:YL:VM8WM8YODSQH
eQv QqPg9JX:IU;HR>IO>JM=NI>OHBRHBRICVIFTIBWI@VL@WL?XM>ZQ>XT@UW?PZ=LY>IW=IS=HP<HP<LPD
fQn R6ON8RI>RH@LMBHQDIVDLVDKXDJYDMYBMYBOXBMXAMZ@OZBPYKMWHMWBNY@PY@NZ@PZ@OY@OZ@PZ@PY@QZ@SZ4 QVP2RZQFZODYQDVOD
gQ~ Q8Q62UY7VX:XU=ZRBXMBVK?TJ>TH>TI>SH>SH=TI<SH<RHFSHHSHETIFRHGNH@LLAIPBITBJVALU@MW@MW@MYBOYBOZBSY@XV<ZQ<XM<YL<ZMF
hR> QmO<=PYBNZBNZBNZBMZBOYBMZBNZBNYANZ@NZBNZ@PZBPYJNYHQRH QHP_OXM>XM<VK=WL>YJ>YL?XL@YNBYSDUYBQZBPY@QZ?SY<XT@TQ=
iQS QQP8>PZBMZBOYBMZBOZAOY>RU8 QbOXAPVCPUD
jQW PoQB3SY4WW9YSBYNDWJDWIDUHDUHBTH?TI>SI?SJ@SH@SH@SH@SH@RI?RH>QJ6 QaOTBPSA
kR% QwO9AOZCNYDNYDMYDMYCNZCMZBMZBMZBNYCOZEOZMLWFLZCNZCNYDQZBRU= QNPHNZQKXNBWM?WN@WM@YL@WM@UO@ Q]PGFSZ?UYAVZBVX@VW>WV>YR>YP=
lQN QoO@FOXEMYDNYCNZBNXANYBMZANW@OY@NY>NZ@NZBNYBNZAOZAOZ@QZ@RT=
mRV QRP)BOZBMYCNZBOYBPZGRXPMZHPRG QJPXPYNEXLDXKBYKAXL@ZNEWUEQY>PZ?OZJLYHOWH R#PV@UN.QN+ R&PV:ZO=XL>YK>YNAXSCTYBQYBQZBSZ@WT<WR8
nR: QZP,APYFNYHMYFOZHOZRMXPOXH QNPUSZPDYN@XM@XLAYKBXMBYQBXU@RZ@QZ@QY>QY=VY;SQ9
oQ} QzP)?HPBISAHVBKWDKXDLYELZDMYBPX@QZATY>XU=ZP;ZM<WM>XI@VJ?VI?UJBSI@RHBPHAMJ?
pR( Q_OzBOZBPYFNYMLZFMZBNY@NZ@PZDNWBNZ@MZ>OY>OZ@OZBNY=PZ<OY= Q[P6NZP@YO@ZPAZUBUYBQZBNYBLY@JV@IV?HT@IT?IR>IQB
qR( QcQT8OHAQHBQH@SH@SIASHATHATI@SHBSINUJKVHFVHDUICRIBNIBIOBHSDIVDJVDKVDLVDLVDMXCLYDPYCTXBYR<ZO:YN9ZOFTPN
rR# Q]O~?NZAMY@NZ@NZDPYMOYJNZHNZFQTG QPPLPYN>YL<WL>XL@XLAZM@XN?ZS4TQ/
sQz QDPt3ZT>ZRBZPCXNFSJ>MI<JL<JL>KK<MJ:PH@SIBUKBWIBZK@WL@ZLAYNBYQ@UX@QYDMYBNS@
tQx QPOyBXQDYQIXOHYQDXQCYQBSPB QeOwHSIFSHDWHDUJA Q[OzHNZBOYBMZAMZBOZCOZDOYBQZATZ>XV@ZRBZP>YO;YM;YJ4
uR& QZP)=MZCLYDNZDMZDOZBQZBRYEXWCYO=YN<ZJ:YLAUJFTHDUHBSHCTHGRPG QtP[HR[>TY@SWA
vQx QFP.?TZARZ@SY@SZ@SZ@UWBYR@ZK@XI@VI?VJ>WI=VJ:SL8
wRK QQP*BPZDOZBOYDOZDQZBRYBVWFYQAYL>WJ>YMFVJKTHGTIDTJDSJD QsPRNTZ>SY?XUAZPBYMAWLBXIBWHDWIDUIBQNA
xQ{ QMP*=UZ>TY<UYBSZHTY@VY<VX=VV=WV=YV<YU8RS6 QZPFGYNFYLDYJFXLFWMFRQF QZPQHGXGIWD
yQz QMP%AQZBQZBPZBQYBSZARZ>SY>VY=XW@PZBNYCLXBMYBKYBKX@JV?JU>IS>IO:IN9OQ8 Q_PqDWKBTIBUIBUICUICTHDUHFTJETKDSOB
zQt QGP*8ZQ=YQ=ZQ=ZS>YS@SYCKXBIV@KU?KU@KV@IWCIYBKV@NYBTVAZQ>ZP>YQ=ZO=ZQ9ZP8ZQ8XR3
äR7 R=Pk:JN=JK=LH?OIBOIISIFRHBNH>LK>IM@HTBHXDJYCLXALXAKZBMZAMY@PYBUXCYQBZLAZKBXKBYIBWK@YMERQH QvO_FRNHSPD R:O]BQTF
öQ} QzP)?HPBISAHVBKWDKXDLYELZDMYBPX@QZATY>XU=ZP;ZM<WM>XI@VJ?VI?UJBSI@RHBPHAMJ? QlO[FQRH R0O_FSNHRPD
üR& QZP)=MZCLYDNZDMZDOZBQZBRYEXWCYO=YN<ZJ:YLAUJFTHDUHBSHCTHGRPG QtP[HR[>TY@SWA QoO[FQRH R3O_FRNHSPD
ßR. Q7QPBQHBRHBRI@RH@SHATHASH@SI?TH@TH@TI@SIASH@UH>SI<TH>UH@UICUKBVJ@UL@UJBYIBZK@ZNAYQ@WW=SZ@OZBMYDMYAIYBKYBKYBLXCNYDRZBUY@VYBSZARZBPYDKXFHTDHQAHN?PP=
ARH Q8Q#@UHBUHBVI@TH>VI@UJATIBXJHXNHZQ?ZP?ZP@ZPBYQBZPDVMDRHDRHDRIDRHCQHCRHBRHDQIDPHBKMFHSFKYDLXBMWBMYBLXBNWDLXCLYALZAMZ@OYAPUH RAP7JPZFQYFPZEPZBQYBQZCQZFSUB
BRL QAPt?RHDTHDTIDTIDTIDTICUHCUJITJFSICTHBUHBTHBUHBUJBTIBSIDVJFZNCZQBYQ@ZS=YU<UW=RZ@OYDMXCLXBLX@LW>LV<KW:KX;KVBHS@HS@IR@IRH R(P,FXT>YT>YU>WWAUYARZBPZBNZAMY@NW@KXCHYCIWBJT@JS@HR>HQ>IO<KM<IK:
CR@ R@OjFUIFUIFTIFRHDQI@NI@JNAHRDJUDKUDJWFIYGJYFKYEKZDKZDMXCMYCMZCNYDNZDOZFPYFPZGQZGRZGSYFSXDVXBYU>YR@ZO@ZM>XN=XN:YL:XL8VM6UM.
DRZ QbO/?ZRFZPGZQDYRAZS@ZT@XT@XW@YY@XY?UX@TXASZASZBPYAPZ?OZ>OY@OYBMZCLYBLY?MX>KX@JXAJVCJVDHWDIVCKTAIUAHUBHSBIQAHO<IM8LK3 QwO/GQZDOZ@OZ?MY@NZ>NZ>NY?NZ>NZ>NZ=NZ>NY>NZ<OZ=PY?NZAOZBQUB
ERN R]O9BIRDHSEHSBHR@HRBIRIITJLUJJWHMZDMXEMXDMXBMXBKZ@OYDKYEMYCMZBOYBOZBQYBSZBUX@XY>ZU?ZSBZQBYPCZODZOCYNBYNBYL@WL>YK2QP/ QPP/FYS@ZRDZPFZNDZODYODZNCYOBXO?
FR< QXOJ8YN>ZPCZPHYNDZO@ZP?YPAZQBZQBZQBZR@XS8 QpOGMPXBOZ@NZ>MZ>NZ>OY<OZDKYDMY@OZ@MZAMZ@OY@MZ@OZ>OX@QU> Q_P,HYRBZQBZQBYQBZP@ZP?ZPA
GRD R(P0AYRBZRBYSBTWBQZBOZCNYBLXAMX@KX@IY?HX>HU>IT?HR>HQ>IM>MI@OHBQHBQICSHCRHDSIDSHDTHDSIBTICTHCUHDVIDVHEWHDVJDVLDVLDXLCZOBZQBYSBYTBWVCSSA
HRW Q}O2DLYDMZCNYBMXBNZCNYDNXDNYDNXDPXFNYGMZBNZBOYBNZBNZAOYAOZAOZ@OZBOZ?QRA Q[P-JZRBYQ@ZP=ZQ=ZQ=ZQ?YQBZQBZQFYNBUI@SI?TH@THBTIBTHBTIBTJDTKH RUP-HPZDOYAOZAOZ@NX>OZ?NZ>OY>OY@PWB
IR. Q]OH8YP<YO>ZPBZQFYOKYNDZPBZQBYQBZQ? R(ODMPZDOZDNZBOZBNYBNZAOZANYANZBOZBNZBNZBNYBNZBOZBPYHKUFHQBHQBHQ>NQ: Q[PyJZR@YQBZPBZQEVQF
JQq QjO48ZQ?YP>ZRCTWFPZFNZFOZFMZDOYDMZDOZDNYDNXBOZBMYBOZBMZBOYBNZCNYCMZDMYDNYEMYDMZDLXDMUDKVBHR@IO<JL:PP8
KRF QzO:BNYDMZDNYCNYDLZDNYDNYBOZHRZPUYESZASZ?SX@TXBTWBUWBVZBXYBYXBXWCXTDSSA QaP-WWMDYN?WM@YKDYJCYLDWKDWLCWLDXLFZKDXLCXLDYLF QaP.RIWDMYBNY@OYANZBNZBNYCOZANZ@PXA
LR4 Q{O9DMXFMXFMWFLYFLXENXENXDMYCNYCMZBNZBMYBNZBNZCPZBPZBQY@RZ=VY=YV>YU?YR@ZP@ZO@ZO?YN;YN8
MS# Q3Q%ATJBTKCUIDVIBUJBTJBUICUKBUIBVI@UH@VH@VHAVHAXJFYMTWJZTIQRILRIG R#Oa]SYNQYEOZFOZFPYFPZFOZFOZFPZFQYGQZGSYJXSEYM@WJBUKCVJBVHAWIBUHAVH@VI@UJ>UJ>VH>VH>VI=VI>UI>WJ>XO<TT<SWBPZDPZFNZEOZDOYDNZDOZBOY@OZ@OZ@PZBOZAPYAPZCPZDQXB
NRa R%OCWSZRUWGRZBQZBQYBQZBQZFQZGQZGQYGRZERZCSYBSZCSZDUZCUXBYRFYKDUHBTIBTHBTHBTIDSHDTHDSHDTHDSIFSHFQHDTIGSHGSHFRHETHESIDRKG R%OJWJUJLWGNYDNZCNZCMYDMZDMZFMZENZDNYDNZFNZDNYCNZDNZFNYFOYDQSD
ORF RFO<AHODHQDIUCJVFJXHMUHKXHJYHLYGNXHMYFMZFNZFNYDNZDOZCOYBPZBPZBQZBRZ@VY<ZW:ZQ>ZP>YM>WM@VL@WLBWKAVJ@VK@WH>UH>UI@UIBSJDTIFSHHRIGQHGQHGQHDOHBOIBLJBNNA
PR> Q@Q&ASI@SHATHATIBSH@THDUIGTJHSHBSI@SJAUHASIBTHBTHBUIBTHCSHFXJLYNBZQBZSBYS@XV@XXBUZBRZBPYBMZBMX@MY>KX>IX@JW?JU>IT=IT<IS=IS>HQEMQJ
QRH QpP]AUZDVZEVYLSYJVZBVYAVX>SR: R#PtLXLHWIHUIHUIGUHFTHFUIDTHCUJHTIHTHFSHFRIDQHDPHBPI<NI<KK>IO@HQBIS@IT@IWBKXDKWFLXGLYIMZKMXINYINZHNYHNZGOYFNZFPYDOZDQZGRYDRZATZ>VW<YS<YSBZNEYNFZMFRQH
RRP Q{O<BSYFOZDNZDMZDNZDMYBMYBNY@OYBPYLQYNUZCTWBUWCUWDVVDUVDVWDVVDVVDXWDYWBZW@VTA Q~O>LXMHYPGYQGZRFZTDZVBXVDUXBRYAPY@MY@LX@HY@IX?IV@IU@IU?HT>HT@IS@HRHPQK QaP@QJVCNX@MYBNYCNYCNYDNZCNZCOWF
SRD QJPo6UY8YW<ZU@ZRDYQEZPDXOFZMFWKDRH>OI;MK<KJ:JL9HL<KM<KM<KM<II<LI<OI>QHBTHFUJFUKFWIDYIFZJGXKFYMFXLEXNDYMBYNBYOBYQAZT>VW<QZANZDLXCLXBLW:
TR< QVOG8ZO>ZP@YOBZQBZPDYPDZQBZQBZQBZQ@YSBSQA R.OAGQZBOYBMZBNYDNYDNZDNZEOZDNYDNZBNZBNYBNZ@NZ@NZ?NZ?OY>QY8
URB QvO7JLWFNWENWEMYDMZDNYDNYDNZDNZDOYDOZDOZDOYDOZCPZBPZBQZAQY>UZ>XW>ZS@YPBXOCXKBYKCXHBXH@VJ@VJBUIBUJBUJBUHAUH@UI@TH@THBTHBSIBSJBSIBTH@RLA
VRD QgO4BQZDPZFPYFOZFPZDPZEPZDPYDQZDPZGPYGQZGPZGQZGQZGQYGRZFUYHZSHXLEUHBUHBTIBUIATIBUHCVICTJBUJDUIDTJDTJEUJFVIFUKFUJFVJFVHHVHHSOH
WS# QjOBBPZGNZFNYEOYDOYBOZBOZBPZBOZDPYDOZEPZEPYDOZDQZFQZGUVLYPFYJBWIBUICWICUICUICUKBSKBUJBUIAUHAVHBYKFWLTTIVUIRTINTIKSJH RGOmPSZCPZ@OZBOZBOYBOZBPZBPYBQZBPZBRZBSYFWUEYP@YK@XHBVIBVJBTKBUIDUIDVHDUHDUIDUIFUHFTHFUIDSIDUHDTHETIDTLB
XRM QoO@BSYFRZFRZFRYDRZBRZBRZ@SZBUXJRXLRZHTZFTZFUZDUYCUXBWYBWVCWSB R#P3JYM@YJ@VK@VMBXJDWJDWIDWKCWIBWHBUH@SL= R4P(@MS@OT= Q~P@LHUBKV@LV@KWBJWAKXDIZDKVDKWFLWFMXD
YRH QfO68QYAQZBQZBRYBRZCRZBSZBTZ@WYBZTDYNBXJ@UM@VK@WK@WI@YI@WJ@VK@VLAXIDXH8QP3 QzP.GOZBPZDNYFNZGOZFNYFNZFOZDOZCOWF
ZRL QoO:FYOEZPDZQBZQBZRBYQBZRBYRBWUFSYDPYBMYBLYBJYBIZDIZDHYDIYDJWDJWDLVDKVDLVDJXCIWBIYAKW@LV@LW>MZFTWFYRBZQBYP@ZPBZPBYQBZQBZOBZQBXQ>
ÄRH Q8Q#@UHBUHBVI@TH>VI@UJATIBXJHXNHZQ?ZP?ZP@ZPBYQBZPDVMDRHDRHDRIDRHCQHCRHBRHDQIDPHBKMFHSFKYDLXBMWBMYBLXBNWDLXCLYALZAMZ@OYAPUH RAP7JPZFQYFPZEPZBQYBQZCQZFSUB RANiBPSF RbNiAPSF
ÖRF RFO<AHODHQDIUCJVFJXHMUHKXHJYHLYGNXHMYFMZFNZFNYDNZDOZCOYBPZBPZBQZBRZ@VY<ZW:ZQ>ZP>YM>WM@VL@WLBWKAVJ@VK@WH>UH>UI@UIBSJDTIFSHHRIGQHGQHGQHDOHBOIBLJBNNA R@NiBOSF RaNiAPSF
ÜRB QvO7JLWFNWENWEMYDMZDNYDNYDNZDNZDOYDOZDOZDOYDOZCPZBPZBQZAQY>UZ>XW>ZS@YPBXOCXKBYKCXHBXH@VJ@VJBUIBUJBUJBUHAUH@UI@TH@THBTHBSIBSJBSIBTH@RLA R<NiBOSF R]NiAPSF
0R: R<O_JHOKHRMISIHT@HW@IY>LX>LY>MZ@MZ>OZ>PY@RZ>SY;TY:XZ:XU:ZR?YO?WM@XK@WI>WH>UI<TH<UH<SH<QH>SI@QH>OH=OIJ
1R: QUP&AXM@WL@WM@XL@XKAYMBYMDYOOWKLSND R6O`RPZBPY@NZ>NZ>OY>NZ?NZ>NZ>NZ>OX@OZ@NY?OZ=RT:
2R: QbOeAYMCZNBYPDZRBYT>VV:SZ>OXBMXBKY@KW@LW@LV@MV@LV>LU=KX@JY@LW@NYFTWIZPBYOBYO@ZP@YP@ZQ>ZQ;ZT6RR3
3R: QaO`AZMBZNBYQAZP@ZR=YT<VX<PZBIX@HW@HVAHWBJXHIUHLQD QmP3LXV@XU:YU8UU9VU:TY;PY>MY@KWBJVBJTBHSAIS@HQ>HO:LP8
4R: Q{OR=KY@KY>KZ>LZ>LZ<MZ;OY>SY>YU>ZP@ZO@ZPDZNBVJ<UI<TJ;TK;TK;UI<UH;RL8 R)P<JOY=OZ<NZ;OY9OY8PZ:PW=
5R: QJPm8YV>YS@YP@ZOBZL@XL@VM@WK?TI>SI=QH;PH9MI:JJ<HL<IO?HQDLKFSH@UJ@WKAXKBZKAYO@ZO=YT<VS8
6R: R2O[BHRAHVAIWAKV@LW@KX?LZ?OYJLWEKX<NX;OY:OZ:PZ9RY8VX8ZT<ZQ>ZN<YM>YL>XL<VM=UL<VK<UK<TI<PH8MI9JM>HPBHQBISAHS>HSJ
7R: QgOX?ZO@ZM>YO<ZO<ZS<UW=RZ@MX?LY>LY>LY>KZ>MYBKVFHO>HQ<OP8 QqP:GOZ?NY>NW@MZ@LY>NY@PZBRXB QzP9HZU=XV=
8R: R4OV:IO>HP?HPCITDJWBMZAOY@SZ:TX8UX;WXFVUFVZ>UZ>UY>SZ@OZ@LZBKXDJVBIU@IT?HS>IN@NIBSHBSIBUJBUJ@UI@WIAWI@WLDUNL R4OV:YV<XX:SY>PZ>KX=KV>HT?HTFITBMRB
9R: QyPt=KNBQI>SI<SH;SH<TI<TH<SH@SINUJLWJFWIEWIEUJAQH<MJ=JN@HQBISBIUAJV>JX@MW@MXAOY@RZ<WW<YS>ZQDXQO
²Qu QkO-=ZM@ZO@YQ>YU:TY<NZ@MX@KX>LV@KX@IY=JX=LV<NZAUUAYP>ZO<ZP=ZP=ZQ:YT3SR. QtOZ=LV=NS=
³Qu QqO#?ZO@YO>YR=ZS<WX=NZ@JW?KV>JU?JWBLWGNSB QyONHXW<XV:WX9TZ<OY?LX@JU?IU>HS>IQ;HO8
₂Qu QAP]=ZM@YO@ZR>YT:TY<NZ@LX@LX>LV@KY@IY=JW=LW<MYAUUAZP>ZO<ZP=ZQ=YQ:YS3SS. QJQ/=KV=OT=
₁Qu Q=Ps=ZK?[I@YJ@ZNBYKJTMD QgPXKRZ@OZ@NZ>OZ>OY>NZ>NZ>OY>OY>NZ=QR=
₃Qu QGPT?ZO@YO>YQ=ZT<VX=OY@JX?JV>KU?JWBLWGMRB QNQ#HYW<XU:WY9TY<OZ?LW@JV?IU>HS>HQ;IO8
₆Qu QfPWDHT>IV?HZ>KY>NZ>NXFLV@LY<NZ<PY<QZ:UX8YU;ZP<XN<WN<WL=VL=UL=UK<TI<PI6OL+NM8IO>HR?IS>JQA
(Qw RFN{HIUFIXFKXDLWALYDLXDLZDKYDMYDMZ@NY@NYBMYBNWANZBOY@OZ?OZ@OY?PZ>QZ>RZ>SY=SY<VX=VW<YU<YT=
)Qw QpO&:VY<TZ<RZ?RYBQZBPZBQYAOZ@QZ@OZ@OZAOY@OZ@NZ@NY@NZ@MYBMZBMY?LX@KYBKZBJYBHT>LQ=
.QV QCPiNTOPRPN
,QV QFPf3QZ8OY;MZ>JY>KW8
:QV QDPiNTOPRQN QWP2NTOP
;QV QHPf3QZ8PY;LZ>JZ>LV8 QWP2NTOP
=R: QFPV8YQ<ZP?ZQBZPBZQBYQBWR= QUP28ZQ=YQBZPBZPBYQ@ZQ@YS8
+R: QFPJ8YQ>ZQBZQBZOHZQFYQBZQBZR@VR= QkPHKRIBQHBQHBRH= QkPHKRYDRXBQYBQX@QY<QR:
-Qw QFPJ8XQ>YP@XPBYPBXQBYR=SS8
·QS QUP/?PVDNUH
/Qw Q2Q2=SH@TIAUJATJBTKBVIBUIBUHAUI@VH@VH@UJ@UJ@VI>UI>UJ?WIAWHAVI@WIBVIDVJFUJFSLD
?R( QgOL>RIBTIBWIDYJ@XN>YO>ZQ=YS>WWARZFQZDPZDMZBOYBMXBKWAKVAJWDJWDKUDKYFKXFMXFNYB QUPsNSOPRPO
!QX Q~O)>PZDMYDMYBMZ@MZ@MY@MZ?NY<NY@NXANYBNZANY@PY@RY: QAPsNSOPRPN
’QA QgO<RSY@OZ<MZ>MW<NV:
éQv QqPg9JX:IU;HR>IO>JM=NI>OHBRHBRICVIFTIBWI@VL@WL?XM>ZQ>XT@UW?PZ=LY>IW=IS=HP<HP<LPD QzOc:UJ@VLBYKA
°Ql R*O)=IP@HR@HV>LX@NYBOZFQYFSZBUX@UU?ZS=ZP@XL@WJ@VHBRIBRHBOHBKI?MN=
"""
}
