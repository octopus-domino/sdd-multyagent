document.querySelector("#go").onclick = async () => { document.querySelector("#result").textContent = await (await fetch("/probe")).text(); };
