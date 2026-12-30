package io.freemytv;

/** Russian copy for the custom UI. Keys are the existing English copy, as in Spanish.java. */
final class Russian {
    private Russian() {}

    static String count(long n, String one, String few, String many) {
        long last = Math.abs(n % 100);
        String word = last >= 11 && last <= 14 ? many
                : last % 10 == 1 ? one : last % 10 >= 2 && last % 10 <= 4 ? few : many;
        return n + " " + word;
    }

    static String text(String english) {
        switch (english) {
            case "Live TV": return "Телеканалы";
            case "All Apps": return "Приложения";
            case "Settings": return "Настройки";
            case "Home Settings": return "Главный экран";
            case "TV Settings": return "Настройки ТВ";
            case "HDMI Inputs": return "Входы HDMI";
            case "Inputs": return "Входы";
            case "Shortcuts": return "Ярлыки";
            case "Weather": return "Погода";
            case "No weather data right now.": return "Сейчас нет данных о погоде.";
            case "Sunrise ": return "Восход ";
            case "Sunset ": return "Закат ";
            case "Crypto": return "Криптовалюты";
            case "24h change": return "изменение за 24 ч";
            case "For You": return "Для вас";
            case "← → to move · OK to drop · Back to cancel": return "← → — переместить · OK — оставить · Назад — отмена";
            case "Moving ": return "Перемещение: ";
            case ", position ": return ", место ";
            case "Couldn't open ": return "Не удалось открыть ";
            case " of ": return " из ";
            case ", tab ": return ", вкладка ";
            case " of 3": return " из 3";
            case "Dollar": return "Доллар";
            case "Series": return "Сериал";
            case "prices from ": return "котировки за ";
            case "Starting…": return "Запуск…";
            case "Original": return "Заводской";
            case "Home Screen, ": return "Главный экран, ";
            case "Screensaver, preview": return "Заставка, предпросмотр";
            case "no ads, with the new screensaver": return "без рекламы, с новой заставкой";
            case "the TV's factory home screen": return "заводской главный экран телевизора";
            case ". In use": return ". Используется";
            case " of 2": return " из 2";
            case "Your TV's home screen and screensaver": return "Главный экран и заставка телевизора";
            case "Home Screen": return "Главный экран";
            case "Rain for the next hours": return "Дождь в ближайшие часы";
            case "Rain until ": return "Дождь до ";
            case "Rain any minute": return "Скоро дождь";
            case "Rain around ": return "Дождь около ";
            case "Air: ": return "Воздух: ";
            case "good": return "хороший";
            case "fair": return "удовлетворительный";
            case "moderate": return "умеренный";
            case "poor": return "плохой";
            case "very poor": return "очень плохой";
            case "extremely poor": return "крайне плохой";
            case "high": return "высокий";
            case "very high": return "очень высокий";
            case "Alder pollen: ": return "Пыльца ольхи: ";
            case "Birch pollen: ": return "Пыльца берёзы: ";
            case "Grass pollen: ": return "Пыльца злаков: ";
            case "Mugwort pollen: ": return "Пыльца полыни: ";
            case "Olive pollen: ": return "Пыльца оливы: ";
            case "Ragweed pollen: ": return "Пыльца амброзии: ";
            case "Today": return "Сегодня";
            case "Today: ": return "Сегодня: ";
            case "Today: day ": return "Сегодня: день ";
            case "Welcome to the world!": return "Добро пожаловать в мир!";
            case "Happy birthday!": return "С днём рождения!";
            case " and ": return " и ";
            case "Photos": return "Фото";
            case "Quote of the day": return "Цитата дня";
            case "Age counter": return "Счётчик возраста";
            case "iCloud photos": return "Фото iCloud";
            case "No album": return "Нет альбома";
            case "First name": return "Имя";
            case "Born on: DD/MM/YYYY": return "Дата рождения: ДД.ММ.ГГГГ";
            case "Save": return "Сохранить";
            case "Remove": return "Удалить";
            case "Invalid date": return "Неверная дата";
            case "Looking for the trailer…": return "Ищем трейлер…";
            case "No trailer for ": return "Нет трейлера для ";
            case "YouTube isn't installed.": return "YouTube не установлен.";
            case "NEW SEASON": return "НОВЫЙ СЕЗОН";
            case "NEW": return "НОВИНКА";
            case "Sleep timer": return "Таймер сна";
            case "Standby in ": return "Сон через ";
            case "Sleep timer off.": return "Таймер сна выключен.";
            case "The TV goes to standby in ": return "Телевизор уснёт через ";
            case "Code": return "Код";
            case "Leave the kid profile": return "Выйти из детского профиля";
            case "Wrong code.": return "Неверный код.";
            case "Wrong code": return "Неверный код";
            case "Kid profile off.": return "Детский профиль выключен.";
            case "Couldn't open the photos.": return "Не удалось открыть фото.";
            case "Kid profile": return "Детский профиль";
            case "Kid profile apps": return "Приложения детского профиля";
            case "New code (4 digits)": return "Новый код (4 цифры)";
            case "4 digits": return "4 цифры";
            case "The home screen shows only the kid profile's apps. The code, on the gear, turns it off.": return "На главном экране только приложения детского профиля. Код на шестерёнке выключает его.";
            case "My photos": return "Мои фото";
            case "Screensaver": return "Заставка";
            case "Nature": return "Природа";
            case "Movies and shows": return "Фильмы и сериалы";
            case "Both": return "Всё вместе";
            case "Photo: ": return "Фото: ";
            case "Preview": return "Предпросмотр";
            case "On the TV: tick “Always allow” and press OK.": return "На телевизоре отметьте «Всегда разрешать» и нажмите OK.";
            case "RECOMMENDATIONS": return "РЕКОМЕНДАЦИИ";
            case "No TMDB key: see the README (config.properties).": return "Нет ключа TMDB: см. README (config.properties).";
            case "Error: ": return "Ошибка: ";
            case "Fetching titles…": return "Загрузка рекомендаций…";
            case "This product uses the TMDB API but is not endorsed or certified by TMDB.": return "Продукт использует API TMDB, но не одобрен и не сертифицирован TMDB.";
            case "COMPARISON": return "СРАВНЕНИЕ";
            case "Home button": return "Кнопка «Домой»";
            case "Free memory": return "Свободная память";
            case "Home screen memory": return "Память главного экрана";
            case "NOTICES": return "УВЕДОМЛЕНИЯ";
            case "None yet.": return "Пока нет.";
            case "No ads, with the new screensaver": return "Без рекламы, с новой заставкой";
            case "The TV's factory home screen": return "Заводской главный экран телевизора";
            case "Switching takes a few seconds; the screen blinks while it measures.": return "Переключение занимает несколько секунд; во время замеров экран мигает.";
            case "now": return "сейчас";
            case "Measuring the original home screen…": return "Замер заводского главного экрана…";
            case "Switching the home screen and screensaver…": return "Переключение главного экрана и заставки…";
            case "Android didn't accept the new home screen": return "Android не принял новый главный экран";
            case "Turning off apps (": return "Отключение приложений (";
            case "Measuring Free My TV…": return "Замер Free My TV…";
            case "Couldn't turn on Free My TV: ": return "Не удалось включить Free My TV: ";
            case "Turning the apps back on…": return "Включение приложений…";
            case "Turning apps back on (": return "Включение приложений (";
            case "Restoring the original home screen…": return "Восстановление заводского главного экрана…";
            case "Original mode: the factory home screen, screensaver and apps are back.": return "Заводской режим: восстановлены главный экран, заставка и приложения.";
            case "the original home screen": return "заводской главный экран";
            case "Original mode, but I couldn't turn back on: ": return "Заводской режим, но не удалось включить: ";
            case "Couldn't go back to the original: ": return "Не удалось восстановить заводской режим: ";
            case "Free My TV's home screen crashed 3 times in a row; I switched back to the original one.": return "Главный экран Free My TV аварийно завершился 3 раза подряд; восстановлен заводской главный экран.";
            case "the home screen": return "главный экран";
            case "the Home button": return "кнопку «Домой»";
            case "the screensaver": return "заставка";
            case "Couldn't check Free My TV: ": return "Не удалось проверить Free My TV: ";
            case "The TV update turned back on ": return "После обновления телевизора снова включены: ";
            case "Turned off what was missing: ": return "Дополнительно отключены: ";
            case "The TV was updated; Free My TV is still on.": return "Телевизор обновлён; Free My TV по-прежнему включён.";
            case "Connecting…": return "Подключение…";
            case "Accept “Allow USB debugging?” on the TV (tick “Always allow”).": return "На телевизоре разрешите отладку по USB и отметьте «Всегда разрешать».";
            case "Language": return "Язык";
            case "Temperature": return "Температура";
            case "Theme": return "Тема";
            case "Automatic": return "Автоматически";
            case "Light": return "Светлая";
            case "Dark": return "Тёмная";
            case "Ambience": return "Атмосфера";
            case "Tonight's picks are shown.": return "«Сегодня вечером» показано.";
            case "Tonight's picks are hidden.": return "«Сегодня вечером» скрыто.";
            case "Switching the home screen…": return "Меняю главный экран…";
            case "Going back to the original…": return "Возвращаю исходный экран…";
            case "Free My TV is on: the Home button opens Free My TV.": return "Free My TV включён: кнопка «Домой» открывает Free My TV.";
            case "Original: Amazon's home screen is back.": return "Оригинал: главный экран Amazon вернулся.";
            case "Fire TV blocks the app's own ADB. Once, on the computer: ": return "Fire TV блокирует собственный ADB приложения. Один раз, на компьютере: ";
            case "Ambience · weather": return "Атмосфера · погода";
            case "Ambience · time of day": return "Атмосфера · по времени суток";
            case "Ambience · mountains": return "Атмосфера · горы";
            case "Change the wall's photos": return "Менять фото на стене";
            case "Every hour": return "Каждый час";
            case "Every ": return "Каждые ";
            case "Photo wall": return "Стена с фото";
            case "Up and down: brightness": return "Вверх и вниз: яркость";
            case "Left and right: colour": return "Влево и вправо: цвет";
            case "OK: turn off": return "OK: выключить";
            case "OK: turn on": return "OK: включить";
            case "Turned off": return "Выключено";
            case "Hold OK: moods": return "Удерживать OK: настроения";
            case "Photo ": return "Фото ";
            case "Lights": return "Свет";
            case "Everything": return "Всё";
            case "Ambience · my photos": return "Атмосфера · мои фото";
            case "LED strip": return "LED-лента";
            case "The LED strip isn't answering: ": return "LED-лента не отвечает: ";
            case "Dim": return "Приглушённый";
            case "Cinema": return "Кино";
            case "White": return "Белый";
            case "Behind the TV": return "За телевизором";
            case "Brightness": return "Яркость";
            case "Colour": return "Цвет";
            case "Moods": return "Настроения";
            case "← → to adjust": return "← → для настройки";
            case "Warm white": return "Тёплый белый";
            case "Night blue": return "Ночной синий";
            case "Violet": return "Фиолетовый";
            case "Red": return "Красный";
            case "Green": return "Зелёный";
            case "Evening": return "Вечер";
            case "Reading": return "Чтение";
            case "On in the evening with the TV": return "Вечером включается с ТВ";
            case "After sunset, 30 min before if it rains": return "После заката, за 30 мин при дожде";
            case "Off with the TV": return "Выключается с ТВ";
            case "Right away": return "Сразу";
            case "After ": return "Через ";
            case "Never": return "Никогда";
            case "Light on": return "Вкл.";
            case "Light off": return "Выкл.";
            case "Hold OK: keep the colour and brightness in use in this mood": return "Удерживайте OK: сохранить текущий цвет и яркость в этом режиме";
            case "Saved in ": return "Сохранено в ";
            case "Back to the original: ": return "Снова исходный: ";
            case "On TV": return "По ТВ";
            case "Tonight on TV": return "Сегодня вечером по ТВ";
            case "Good night": return "Спокойной ночи";
            case "Tonight on": return "Сегодня вечером на";
            case "Tonight: apps": return "Сегодня вечером: приложения";
            case "None": return "Нет";
            case "“Tonight” only suggests what's on the services turned on.": return "«Сегодня вечером» предлагает только то, что есть во включённых сервисах.";
            case "Tonight": return "Сегодня вечером";
            case "Weather widget": return "Виджет погоды";
            // What TalkBack reads on the drawer's weather card (#47)
            case ". High ": return ". Максимум ";
            case ", low ": return ", минимум ";
            case " Next hours: ": return " Ближайшие часы: ";
            case " Sunrise ": return " Восход ";
            case " Sunset ": return " Закат ";
            case "City": return "Город";
            case "Searching…": return "Поиск…";
            case "Type the city's name": return "Введите название города";
            case "Search": return "Найти";
            case "Cancel": return "Отмена";
            case "No city with that name.": return "Город с таким названием не найден.";
            case "Couldn't search now: ": return "Не удалось выполнить поиск: ";
            case "Quotes widget": return "Виджет котировок";
            case "On": return "Вкл.";
            case "Off": return "Выкл.";
            case "Shelf": return "Избранные приложения";
            case "on the shelf, place ": return "в избранном, позиция ";
            case "not on the shelf": return "не в избранном";
            case "Remote Buttons": return "Кнопки пульта";
            case "Netflix button": return "Кнопка Netflix";
            case "YouTube button": return "Кнопка YouTube";
            case "Prime Video button": return "Кнопка Prime Video";
            case "TCL Channel button": return "Кнопка TCL Channel";
            case "Nothing": return "Ничего";
            case "Not installed": return "Не установлено";
            case ", selected": return ", выбрано";
            case "OK or the arrows change the value.": return "Нажмите OK или стрелки, чтобы изменить значение.";
            case "OK picks, Back cancels.": return "OK — выбрать, «Назад» — отменить.";
            case "Disney and Globoplay: the TV itself controls those buttons.": return "Кнопками Disney и Globoplay управляет сам телевизор.";
            case "YouTube, Prime Video and Google Play: the TV itself controls those buttons.": return "Кнопками YouTube, Prime Video и Google Play управляет сам телевизор.";
            case "These are the TCL remote's buttons: on this TV, the buttons work as they always did.": return "Это кнопки пульта TCL: на этом телевизоре они работают как прежде.";
            case "Explore": return "Обзор";
            case "Movies": return "Фильмы";
            case "Shows": return "Сериалы";
            case "Clear": return "Ясно";
            case "Mostly Sunny": return "Малооблачно";
            case "Mostly Clear": return "Малооблачно";
            case "Partly Cloudy": return "Переменная облачность";
            case "Cloudy": return "Облачно";
            case "Fog": return "Туман";
            case "Drizzle": return "Морось";
            case "Heavy Rain": return "Сильный дождь";
            case "Snow": return "Снег";
            case "Thunderstorms": return "Гроза";
            case "Rain": return "Дождь";
            case "On · ": return "В избранном · ";
            case "OK adds or removes · ← → change the order": return "OK — добавить или убрать · ← → — изменить порядок";
            case "Couldn't open TV Settings": return "Не удалось открыть настройки телевизора";
            case "THIS MORNING": return "ЭТИМ УТРОМ";
            case "THIS AFTERNOON": return "СЕГОДНЯ ДНЁМ";
            case "TONIGHT": return "СЕГОДНЯ ВЕЧЕРОМ";
            case "Action & Adventure": return "Боевик и приключения";
            case "Sci-Fi & Fantasy": return "Фантастика и фэнтези";
            case "War & Politics": return "Война и политика";
            case "Kids": return "Для детей";
            case "News": return "Новости";
            case "Soap": return "Мыльная опера";
            case "Talk": return "Ток-шоу";
            case "": return "";
            case "Free My TV's home screen ran into a problem.\nGoing back to the TV's original home screen…": return "Ошибка главного экрана Free My TV.\nВозвращаемся к заводскому главному экрану…";
            case "debugging is off on the TV (port 5555 closed)": return "отладка на телевизоре выключена (порт 5555 закрыт)";
            case "debugging permission wasn't accepted on the TV": return "на телевизоре не разрешена отладка";
            case "the TV's ADB didn't respond": return "ADB телевизора не ответил";
            case "the TV's ADB closed the connection": return "ADB телевизора закрыл соединение";
            case "the TV asked for TLS (wireless debugging); use USB debugging": return "телевизор запросил TLS (беспроводная отладка); используйте отладку по USB";
            case "unexpected reply from ADB": return "неожиданный ответ ADB";
            case "the TV rejected the app's key": return "телевизор отклонил ключ приложения";
            case "ADB refused the command": return "ADB отклонил команду";
            case "invalid ADB message": return "некорректное сообщение ADB";
            case "ADB message too large": return "слишком большое сообщение ADB";
            case "the TV's first setup saved the Wi-Fi, and turning it off would erase those networks. "
                    + "In Settings → Network & Internet, forget the network and connect again (networks out of range don't "
                    + "show there: Claude Code can remove them from your computer), then try once more.":
                return "Сети Wi-Fi сохранены приложением первоначальной настройки телевизора. Его отключение удалит эти сети. "
                        + "В разделе «Настройки → Сеть и Интернет» забудьте сеть и подключитесь заново, затем повторите попытку. "
                        + "Недоступные сети там не отображаются: Claude Code может удалить их с компьютера.";
            default:
                // Notices are saved in the language in use when they were generated.
                String[] prefixes = {"Couldn't check Free My TV: ", "Couldn't turn on Free My TV: ",
                        "Couldn't go back to the original: ", "Original mode, but I couldn't turn back on: "};
                for (String p : prefixes) if (english.startsWith(p)) return text(p) + text(english.substring(p.length()));
                String shelfPrefix = "OK adds or removes (up to ";
                String shelfSuffix = "). ← → change the order.";
                if (english.startsWith(shelfPrefix) && english.endsWith(shelfSuffix)) {
                    String n = english.substring(shelfPrefix.length(), english.length() - shelfSuffix.length());
                    return "OK — добавить или убрать (до " + n + "). ← → — изменить порядок.";
                }
                if (english.startsWith("Free My TV is on: the Home button opens Free My TV, ")) {
                    return "Free My TV включён: кнопка «Домой» открывает Free My TV; отключено приложений: " + english.substring(52).replace(" apps turned off.", ".");
                }
                String prefix = "Free My TV is on: new home screen and screensaver, ";
                if (english.startsWith(prefix) && english.endsWith(" apps turned off.")) {
                    String n = english.substring(prefix.length(), english.length() - " apps turned off.".length());
                    return "Free My TV включён: новый главный экран и заставка; отключено приложений: " + n + ".";
                }
                if (english.startsWith("On · ") && english.endsWith(" titles from the TV's apps, 3 new ones every hour.")) {
                    String n = english.substring(5, english.length() - " titles from the TV's apps, 3 new ones every hour.".length());
                    return "Вкл. · Рекомендаций из приложений телевизора: " + n + "; 3 новых каждый час.";
                }
                if (english.endsWith(" min ago")) return english.substring(0, english.length() - 8) + " мин назад";
                if (english.endsWith(" h ago")) return english.substring(0, english.length() - 6) + " ч назад";
                if (english.endsWith(" days ago")) {
                    try { return count(Long.parseLong(english.substring(0, english.length() - 9)), "день", "дня", "дней") + " назад"; }
                    catch (NumberFormatException ignored) { return english; }
                }
                return english;
        }
    }
}
