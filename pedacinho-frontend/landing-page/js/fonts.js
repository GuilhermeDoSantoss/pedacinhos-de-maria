/**
 * Fontes da Landing (Fraunces e Inter, do Google Fonts) carregadas SEM bloquear a primeira pintura.
 *
 * Antes, as fontes vinham de um @import no css/variables.css. Um @import dentro de uma folha de estilo do <head>
 * bloqueia a renderização da página inteira até o Google responder: com fonts.googleapis.com lento ou bloqueado
 * (rede móvel ruim, DNS lento, filtro de rede), a Landing ficava em branco por vários segundos e parecia "não
 * carregar" até a pessoa apertar F5. Uma folha inserida por script não bloqueia a renderização: a página aparece
 * na hora com as fontes de reserva (Georgia e a fonte do sistema, definidas em variables.css) e troca para
 * Fraunces/Inter quando elas chegam (display=swap). Se as fontes nunca chegarem, nada muda além da fonte.
 */
(function loadLandingFonts(doc) {
    const HREF = 'https://fonts.googleapis.com/css2?family=Fraunces:opsz,wght@9..144,600;9..144,700'
        + '&family=Inter:wght@400;500;600;700;800&display=swap';
    if (doc.querySelector(`link[rel="stylesheet"][href="${HREF}"]`)) return;
    const link = doc.createElement('link');
    link.rel = 'stylesheet';
    link.href = HREF;
    doc.head.appendChild(link);
}(document));
