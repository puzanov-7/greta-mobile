package app.lavina.greta.core

/**
 * Правовая защита и водяные знаки.
 *
 * © ООО «КВАНТЪ» (LLC "KVANTT"), 2026. Все права защищены.
 * ИНН 5024262519 · ОГРН 1265000044748 · llc-kvantt@yandex.ru
 *
 * ВАЖНО ПО КОММЕРЧЕСКОЙ ТАЙНЕ
 * ---------------------------------
 * Это приложение — КЛИЕНТ. Прогнозные модели, их весовые
 * коэффициенты, архитектура ансамбля и алгоритмы оптимизации
 * НА СЕРВЕРЕ и в клиент НЕ ПОСТАВЛЯЮТСЯ. Клиент получает только
 * готовые числа (свечи, прогнозную доходность, вероятность) —
 * восстановить по ним «ноу-хау» невозможно без серверной части,
 * исходных данных и периода накопления статистики.
 *
 * Любая попытка декомпиляции с целью извлечения серверных
 * алгоритмов является нарушением Закона о коммерческой тайне
 * (ФЗ №98-ФЗ) и лицензионного соглашения.
 */
object Legal {

    /** Владелец прав. */
    val COPYRIGHT_HOLDER: String get() = app.lavina.greta.i18n.L.t("ООО «КВАНТЪ» (LLC \"KVANTT\")")

    /** Год и формула копирайта. */
    val COPYRIGHT_LINE: String get() = app.lavina.greta.i18n.L.t("© 2026 ООО «КВАНТЪ» · ИНН 5024262519 · ОГРН 1265000044748")

    /** Контакт правообладателя. */
    const val CONTACT = "llc-kvantt@yandex.ru"

    /** Короткая пометка собственности для футера. */
    val PROPRIETARY_SHORT: String get() = app.lavina.greta.i18n.L.t("Проприетарное ПО · KVANTT LLC")

    /**
     * Полный текст-предупреждение (экран «О программе»).
     */
    private val LICENSE_TEXT_RU: String = """
        ПРОПРИЕТАРНАЯ ЛИЦЕНЗИЯ

        Программа «ГРЭТА» (GRETA Mobile) является собственностью
        $COPYRIGHT_HOLDER и защищена законодательством РФ
        об авторском праве и коммерческой тайне.

        Строго запрещается:
          • декомпилировать, дизассемблировать, модифицировать
            или иным образом извлекать исходный код;
          • распространять, продавать, сдавать в аренду или
            передавать приложение третьим лицам без письменного
            разрешения правообладателя;
          • использовать приложение для создания производных
            продуктов или сервисов;
          • удалять или скрывать знаки авторского права.

        Прогнозные модели, весовые коэффициенты и алгоритмы
        ансамбля являются коммерческой тайной (ноу-хау) и
        находятся ИСКЛЮЧИТЕЛЬНО на сервере. Приложение получает
        только результаты вычислений.

        Нарушение влечёт гражданскую, административную
        и уголовную ответственность (ст. 146, 147 УК РФ;
        ФЗ №98-ФЗ «О коммерческой тайне»).

        Правообладатель: $COPYRIGHT_HOLDER
        Контакт: $CONTACT
    """.trimIndent()

    /** #E-323: English license text (international-law wording). */
    private val LICENSE_TEXT_EN: String = """
        PROPRIETARY LICENSE

        The "GRETA" program (GRETA Mobile) is the property of
        $COPYRIGHT_HOLDER and is protected by international
        copyright and trade-secret law.

        Strictly prohibited:
          • to decompile, disassemble, modify or otherwise
            extract the source code;
          • to distribute, sell, lease or otherwise transfer the
            application to third parties without written consent
            of the rights holder;
          • to use the application to create derivative products
            or services;
          • to remove or hide copyright notices.

        Forecasting models, weights and ensemble algorithms are
        trade secrets (know-how) and reside EXCLUSIVELY on the
        server. The application receives computation results only.

        Violation entails civil, administrative and criminal
        liability under applicable law (including the EU Software
        Directive 2009/24/EC and the US Digital Millennium
        Copyright Act where applicable).

        Rights holder: $COPYRIGHT_HOLDER
        Contact: $CONTACT
    """.trimIndent()

    val LICENSE_TEXT: String
        get() = if (app.lavina.greta.i18n.L.current == app.lavina.greta.i18n.Strings.Lang.EN)
            LICENSE_TEXT_EN else LICENSE_TEXT_RU

    /**
     * Водяной знак — невидимая метка сборки.
     *
     * Встраивается в строковые константы при компиляции через
     * buildConfigField. Служит доказательством происхождения
     * конкретного APK при расследовании утечек: по метке можно
     * определить, какая сборка утекла.
     */
    const val WATERMARK = "GRETA/2026/KVANTT/7f3a9c1e/kmp-3.0.0"

    /**
     * Пользовательское соглашение о Токенах и невозвратности
     * оплаченного цифрового контента.
     *
     * Ст. 26.1 Закона РФ № 2300-1 «О защите прав потребителей»:
     * стоимость цифрового контента, предоставленного с согласия
     * потребителя в полном объёме в момент оплаты, возврату
     * не подлежит.
     */
    private val TOKENS_TERMS_RU: String = """
        ТОКЕНЫ ПЛАТФОРМЫ И ЦИФРОВОЙ КОНТЕНТ

        1. Токен — внутренняя условная единица учёта для доступа
        к функционалу Платформы «ГРЭТА». Токен НЕ является платёжным
        средством, электронными деньгами, цифровой валютой
        (ФЗ № 259-ФЗ), ценной бумагой или финансовым инструментом,
        не удостоверяет прав требования и не конвертируется
        обратно в денежные средства.

        2. Токены приобретаются исключительно для доступа
        к информационно-аналитическому цифровому контенту.

        3. Цифровой контент предоставляется Пользователю
        в полном объёме В МОМЕНТ совершения оплаты.

        4. В соответствии со ст. 26.1 Закона РФ от 07.02.1992
        № 2300-1 «О защите прав потребителей» стоимость цифрового
        контента, предоставленного с согласия Пользователя
        в полном объёме в момент оплаты, НЕ ПОДЛЕЖИТ ВОЗВРАТУ.
        Совершая оплату Токенов, Пользователь выражает согласие
        на немедленное предоставление цифрового контента и тем
        самым УТРАЧИВАЕТ ПРАВО на отказ от услуги и возврат
        уплаченных денежных средств.

        5. Неиспользованный остаток Токенов не подлежит обмену
        на денежные средства, возврату или передаче третьим лицам.

        6. Ошибки, неточности прогнозов, перерывы в работе
        Платформы, а также отсутствие результата НЕ являются
        основанием для возврата Токенов и/или денежных средств.

        7. Использование приложения означает полное и безоговорочное
        принятие настоящих условий (ст. 438 ГК РФ).
    """.trimIndent()

    /** #E-323: English tokens terms (international-law wording). */
    private val TOKENS_TERMS_EN: String = """
        PLATFORM TOKENS AND DIGITAL CONTENT

        1. A Token is an internal accounting unit used to access
        the features of the GRETA Platform. A Token is NOT a means
        of payment, electronic money, digital currency, a security
        or a financial instrument; it does not evidence any claim
        and is not convertible back into money.

        2. Tokens are purchased solely for access to information
        and analytical digital content.

        3. Digital content is supplied to the User IN FULL at the
        moment of payment.

        4. Digital content supplied in full at the moment of payment
        with the User's consent is NON-REFUNDABLE. By paying for
        Tokens the User consents to immediate supply of digital
        content and thereby loses the right to withdraw from the
        service and to a refund.

        5. Any unused Token balance may not be exchanged for money,
        refunded or transferred to third parties.

        6. Forecast errors or inaccuracies, Platform downtime, or
        absence of results are NOT grounds for a refund of Tokens
        and/or money.

        7. Use of the application constitutes full and unconditional
        acceptance of these terms.
    """.trimIndent()

    val TOKENS_TERMS: String
        get() = if (app.lavina.greta.i18n.L.current == app.lavina.greta.i18n.Strings.Lang.EN)
            TOKENS_TERMS_EN else TOKENS_TERMS_RU

    /** Короткая пометка для экрана покупки. */
    val TOKENS_NOTICE: String get() = app.lavina.greta.i18n.L.t("Цифровой контент. Возврат средств не предусмотрен (ст. 26.1 Закона «О защите прав потребителей»).")

    /** Видимый водяной знак для отладки (в релизе не показывается). */
    const val BUILD_TAG = "KMP-3.0.0"

    /**
     * Отпечаток сборки: показывает на экране «О программе», чтобы
     * пользователь мог сообщить его в поддержку и мы понимали,
     * какая именно сборка у него стоит.
     */
    fun buildFingerprint(): String = "$BUILD_TAG · ${WATERMARK.takeLast(8)}"
}
