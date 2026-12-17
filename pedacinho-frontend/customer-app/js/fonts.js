/**
 * Fontes do Customer App (Fraunces e Inter, do Google Fonts) carregadas SEM bloquear a primeira pintura.
 *
 * Antes, as fontes vinham de um @import no css/variables.css. Um @import numa folha do <head> bloqueia a
 * renderização da página inteira até o Google responder: com fonts.googleapis.com lento ou bloqueado, a tela
 * ficava vazia (medido no Chromium: primeira pintura aos 15 s com o Google respondendo em 15 s). Uma folha inserida
 * por script não bloqueia: a interface aparece na hora com as fontes de reserva (variables.css) e troca para
 * Fraunces/Inter quando elas chegam (display=swap). Se nunca chegarem, nada muda além da fonte.
 * Mesmo mecanismo da Landing (landing-page/js/fonts.js). Script clássico com async: não depende dos módulos da
 * aplicação e roda mesmo que algum deles falhe.
 */
(function loadFonts(doc) {
    const HREF = 'https://fonts.googleapis.com/css2?family=Fraunces:opsz,wght@9..144,400;9..144,600;9..144,700'
        + '&family=Inter:wght@400;500;600;700&display=swap';
    if (doc.querySelector(`link[rel="stylesheet"][href="${HREF}"]`)) return;
    const link = doc.createElement('link');
    link.rel = 'stylesheet';
    link.href = HREF;
    doc.head.appendChild(link);
}(document));
