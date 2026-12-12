const stages:Record<string,string>={repo:"Проверка репозитория",read:"Чтение из GitHub",tree:"Запись файлов",commit:"Создание коммита",create:"Создание ветки",update:"Обновление ветки",write:"Запись в GitHub"};
export function gitError(code:string){
 const match=/^bpmn-git-api-(repo|read|tree|commit|create|update|write)-(\d{3}|permission|limit|large|tls|timeout|network)$/.exec(code);
 if(!match)return;
 const [,stage,reason]=match;
 const write=!["repo","read"].includes(stage);
 const hints:Record<string,string>={
  "401":"GitHub не принял токен сервера. Проверьте срок действия и обновите токен при перезапуске.",
  "403":write?"GitHub запретил запись. Проверьте доступ токена к репозиторию, разрешение Contents → Read and write и правила ветки.":"GitHub запретил чтение. Проверьте доступ токена к репозиторию.",
  "404":"Репозиторий или объект недоступен. Проверьте выбранный репозиторий, права токена и базовую версию.",
  "409":"Конфликт версий в GitHub. Проверьте состояние ветки перед повтором.",
  "422":"GitHub отклонил данные. Проверьте правила ветки и не создана ли она параллельно.",
  permission:write?"GitHub подтвердил нехватку прав токена. Проверьте доступ к репозиторию и Contents → Read and write в разделе «Подключения и интеграции».":"GitHub подтвердил нехватку прав токена на чтение.",
  limit:"Достигнут лимит запросов GitHub. Повторите позже.",
  large:"Слишком большой ответ GitHub.",
  tls:"Не удалось установить защищённое соединение с GitHub. Проверьте сертификаты Java.",
  timeout:"Истекло время ожидания GitHub. Проверьте состояние ветки.",
  network:"Проверьте подключение сервера к api.github.com."
 };
 return stages[stage]+(/^\d/.test(reason)?" (GitHub "+reason+")":"")+". "+(hints[reason]??"GitHub не подтвердил операцию.");
}
