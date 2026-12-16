export type RetryCounts={technical:number;content:number;contentLimit:number;preflight:string};
export function retrySummary(c:RetryCounts){
 return "Попытки по содержанию · "+c.content+" из "+c.contentLimit+" · Технические сбои · "+c.technical;
}
const exits:Record<string,string>={
 auth:"Проверьте вход командой codex.cmd login status и повторно авторизуйтесь при необходимости.",
 quota:"Возможен исчерпанный лимит использования. Проверьте остаток и время обновления лимита.",
 rate:"Сервис ограничил частоту запросов. Подождите перед повтором.",
 disk:"Проверьте свободное место и доступ к временной папке.",
 memory:"Возможна нехватка памяти. Проверьте нагрузку на компьютер.",
 network:"Проверьте соединение с сервисом и доступность сети.",
 provider:"Сервис модели временно недоступен. Проверьте состояние сервиса перед повтором.",
 context:"Возможен выход за окно контекста. Проверьте настройки памяти и размер задания.",
 model:"Проверьте доступность выбранной модели для этой учётной записи.",
 mcp:"Проверьте запуск MCP и доступность общей памяти.",
 unknown:"Причина не определена. Проверьте подключение и журнал адаптера."
};
export function exitGuidance(code:string){
 if(code.endsWith("codex-exit-error"))return "Процесс Codex завершился с ошибкой. Старая версия адаптера не сохранила причину. Проверьте подключение.";
 const m=code.match(/(?:^|-)codex-exit-([a-z]+)-(n?\d{1,10})$/);
 if(!m||!Object.hasOwn(exits,m[1]))return "";
 return "Codex завершился с кодом "+m[2].replace(/^n/,"−")+". "+exits[m[1]];
}
const causes:Record<string,string>={
 "integration-adapter-login":"Вход Codex не подтверждён. Проверьте codex.cmd login status.",
 "integration-adapter-version":"Версия Codex не совпадает с версией профиля. Проверьте codex.cmd --version.",
 "integration-adapter-timeout":"CLI не ответил вовремя. Проверьте нагрузку и запущенные процессы.",
 "integration-adapter-local":"Не удалось запустить CLI или записать временный файл. Проверьте установку и права.",
 "integration-adapter-disk":"Недостаточно места для временных файлов.",
 "integration-adapter-quarantined":"Адаптер заблокирован после незавершённой остановки. Проверьте процессы и перезапустите стенд после завершения вызовов.",
 "integration-adapter":"Адаптер не подтвердил готовность. Проверьте обновление шлюза и адаптера.",
 "project-model-changed":"Профиль запуска расходится с каталогом. Сверьте версию и SHA модели.",
 "integration-unavailable":"Проверка модели недоступна. Проверьте Model Gateway.",
 "integration-network":"Нет связи со шлюзом. Проверьте Model Gateway и адаптер.",
 "integration-interrupted":"Проверка подключения прервана. Повторите проверку."
};
export function preflightGuidance(code:string){
 return causes[code]??(/^integration-http-\d{3}$/.test(code)?"Шлюз вернул HTTP "+code.slice(-3)+". Проверьте доступ и состояние адаптера.":"");
}
