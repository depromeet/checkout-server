package com.depromeet.checkout.core.chat

/**
 * 담은 정보의 개수나 담은 순서를 묻는 질문인지 문장만 보고 판정한다("몇 개 담았어?", "가장 최근에 담은 거 보여줘").
 *
 * 채팅은 질문과 내용이 비슷한 저장물을 최대 [ChatAnswer.MAX_SOURCES] 개만 찾아 답하므로, 전체를 세거나 담은 순서로 줄 세워야 하는
 * 질문에는 맞는 답을 줄 수 없다. 잘못 걸면 답할 수 있는 질문을 막고, 놓치면 지금처럼 찾아서 답할 뿐이다. 그래서 애매하면 거짓이다.
 * "재료 몇 개야?", "최근 담은 글 중에 조용한 카페"처럼 찾을 내용이 있는 질문은 거짓이어야 한다.
 */
internal fun asksCountOrOrder(question: String): Boolean {
    val text = question.replace(WHITESPACE, "")
    if (ABOUT_CONTENT.containsMatchIn(text)) return false
    return COUNT_ORDER_PATTERNS.any { it.containsMatchIn(text) }
}

private val WHITESPACE = Regex("""\s+""")

/**
 * 있으면 개수 · 순서 낱말이 있어도 찾을 내용이 있는 질문이다.
 * 글의 내용을 가리키는 말("날짜순으로 정렬하는 방법", "날짜순으로 정리해주는 앱")과, 몇 개 담아 뒀다고 말한 뒤 그것을 찾는 말("카페 몇 개 담아뒀는데 어디였지")이다.
 */
private val ABOUT_CONTENT = Regex(
    "방법|[는리]법|템플릿|꿀?팁|소개한|소개된|추천한|추천된|나온|[이그]글에서" +
        "|(?:보여|알려|찾아|골라|정리해|정렬해|나열해)(?:주는|주던|준|둔|놓은|놨던)" +
        "|몇(?:개|건|편|가지|장)[가-힣]*(?:[는던텐]데|던[거것게글곳]|거든|으면)[가-힣]",
)

// 아래 낱말과 문형은 모두 띄어쓰기를 뺀 문장에 맞춘다. 그래서 낱말이 이어져 다른 말이 되지 않는지 봐야 한다("담은 순두부" → "담은순").
// "넣은 · 넣었"은 요리 재료에 흔히 쓰여 담았다는 말로 보지 않는다.
private const val SAVED =
    "(?:담은|담긴|담았던|담아둔|담아놓은|담아놨던|담아논|저장한|저장된|저장했던|저장해둔|저장해놓은" +
        "|모은|모아둔|모았던|스크랩한|스크랩해둔|북마크한|넣어둔)"
private const val SAVED_END =
    "(?:담았|담아[뒀놨]|담겨있|저장했|저장해[뒀놨]|저장돼있|저장되어있|모았|모아[뒀놨]|스크랩했|북마크했|넣어[뒀놨])"
private const val THING = "(?:저장물|거|것|꺼|게|건|글|링크|정보|자료)"
private const val CATEGORY =
    "(?:맛집|장소|제품|쇼핑|레시피|생활|업무|학습|콘텐츠|아티클|디자인|아이디어|쿠폰|티켓|기프티콘|기타)"
private const val NUMBER = """(?:\d+|한|하나|두|둘|세|셋|네|넷|다섯|여섯|일곱|여덟|아홉|열)"""
private const val N_ITEMS = "(?:$NUMBER(?:개|건|편|가지)?)"
private const val MOST = "(?:가장|제일|젤|맨)"
private const val END = """[?!.~ㅋㅎㅠㅜ]*$"""
private const val SHOW = "(?:좀|만|을|를)?(?:다시)?(?:띄워|보여|알려|찾아|뽑아|골라|꺼내|요약|정리해|정리좀)[가-힣]*"

private const val HOW_MANY = "(?:총|전부|모두|다)?몇(?:개|건|편|갠|갯수|가지|장)"
private const val ABOUT = "(?:이나|나|씩|쯤|정도|정도나)?"
private const val IS =
    "(?:야|이야|지|이지|일까|인가|인가요|예요|이에요|에요|이죠|인지|인지요|갠지|나돼|나되|나될까|이나돼|돼|쯤돼|쯤되지|쯤이야" +
        "|였[가-힣]*|됐[가-힣]*|되[가-힣]*|될까)"
private const val TELL = "(?:궁금[가-힣]*|알려[가-힣]*|세[줘어][가-힣]*|말해[가-힣]*)?"

/** "맛집 몇 개 알려줘"는 몇 개 골라 달라는 말일 수 있어, 세어 달라는 말만 받는다. */
private const val COUNT_IT = "(?:세[줘어]|궁금)[가-힣]*"

/** 세는 말 바로 앞에 와야 하는 말. 다른 낱말("재료", "앱")이 오면 글의 내용을 묻는 것이다. */
private const val COUNTED =
    "(?:^(?:내|나|내가)?$THING?|$SAVED$THING?|(?:들어있는|분류된)$THING|저장물|링크|$CATEGORY$THING?|카테고리|카테고리별|지금까지)" +
        "(?:들)?(?:에는|에|이|가|은|는|로|만|의)?(?:전체|총)?"
private const val COUNT_WORD = "(?:개수|갯수)"
private const val ASK_COUNT = "(?:가|를|는|좀|만)?(?:몇|알려|세[줘어]|궁금|어떻게|얼마|뭐|$END)"
private const val MANY_OR_FEW = "(?:많[은아]|적[은어])"

private const val WHEN_SAVED =
    "(?:$MOST(?:최근|마지막|처음|먼저|나중|옛날|오래전|오래)(?:에|으로)?|마지막(?:에|으로)|(?:맨)?처음(?:에|으로)?|첫번째로" +
        "|방금(?:전에)?|직전에|$NUMBER(?:번째로)(?:최근에)?)"
private const val WHAT = "(?:$SHOW|(?:뭐|뭔|무엇|어디|언제|어떤|궁금|였)[가-힣]*)?"

private const val SORTED =
    "(?:(?:최신|오래된|저장|저장한|담은|날짜|저장일|최근)(?:날짜)?(?:순(?:으로)?|순서(?:대로|로))|(?:최신|오래된|날짜|저장일)순대로)"

private val COUNT_ORDER_PATTERNS = listOf(
    // 개수
    "$COUNTED$HOW_MANY$ABOUT(?:$IS|(?:들어)?있[가-힣]*|남[았아][가-힣]*|쌓[였이][가-힣]*|$SAVED_END[가-힣]*)(?:좀)?$TELL$END",
    "$COUNTED$HOW_MANY$ABOUT(?:(?:좀)?$COUNT_IT)?$END",
    "$HOW_MANY$ABOUT$SAVED_END[가-힣]*$TELL$END",
    "^(?:전부|모두|다|총)(?:합치면|합쳐서|합해서|합하면)?몇(?:이나|개나?)?$IS$END",
    "(?:$SAVED|저장물)(?:$THING|$CATEGORY)?(?:들)?(?:의)?(?:총|전체)?(?:$COUNT_WORD|수)$ASK_COUNT",
    "(?:$COUNTED|저장)$COUNT_WORD$ASK_COUNT",
    "(?:$SAVED$THING|저장물)(?:들)?(?:좀|을|를)?(?:다|전부|모두|총)?세[어줘][가-힣]*$END",
    "얼마나(?:많이)?(?:담았|저장했|스크랩했|북마크했)",
    // 어느 카테고리가 많은지
    "$MOST(?:많이|적게)(?!모)(?:$SAVED(?:카테고리|분야|종류|주제|게|건|거|곳|데)(?!중)|$SAVED_END)",
    "(?:뭘|뭐를|무엇을|어디에|어느걸)(?:더|$MOST)?많이(?:$SAVED_END|저장하)",
    "카테고리(?:중에|중|에서|별로|가)?(?:뭐가|어디가|어느게|어떤게)?$MOST$MANY_OR_FEW",
    "^(?:뭐가|어디가|어느게|어떤게)$MOST$MANY_OR_FEW[가-힣]{0,4}$END",
    "$CATEGORY[이가]많아[?,]?$CATEGORY[이가]많아$END",
    // 정렬
    "$SORTED(?:$SAVED)?(?:$THING|$CATEGORY|전부|다|쭉)?(?:$N_ITEMS(?:만)?)?(?:$SHOW|(?:나열|정렬)(?:해[가-힣]*)?|(?:볼래|보고싶|부탁)[가-힣]*)?$END",
    "(?:최신|오래된)(?:글|거|것|꺼|링크)?부터(?:$SHOW)?$END",
    // 가장 최근 · 마지막 · 처음에 담은 것. 뒤에 찾을 내용이 이어지면 맞지 않는다.
    "$WHEN_SAVED(?:내가)?(?:$SAVED|저장)(?:$THING|$CATEGORY)?$N_ITEMS?(?:만|이|가|은|는|을|를|들)?$WHAT$END",
    "(?:^(?:내|나)?|$SAVED$THING?중(?:에|에서)?)$MOST(?:최근|최신|마지막|처음|오래된)$THING$N_ITEMS?(?:만|이|가|은|는|을|를)?$WHAT$END",
    "$MOST(?:최근|최신|마지막|처음|오래된)저장물$N_ITEMS?(?:만|이|가|은|는|을|를)?$WHAT$END",
    // 최근에 담은 것 N개
    "(?:최근|요근래|근래)(?:에|에내가)?$SAVED?(?:순으로)?$THING?(?:들)?(?:중|중에|중에서)?(?:딱)?$N_ITEMS(?:만|를|을)?(?:$SHOW)?$END",
).map(::Regex)
