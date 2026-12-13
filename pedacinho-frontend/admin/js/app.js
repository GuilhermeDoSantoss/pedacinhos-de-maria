import { qs, show, hide } from './utils/domHelpers.js';
import { hasValidSession, clearSession } from './session.js';
import { initAdminGate } from './adminGate.js';
import { initUsersView, loadUsers } from './usersView.js';

function bootstrap() {
    // Ouvintes registrados uma única vez por carga de página. Voltar ao login (sessão expirada, 403) e entrar
    // de novo só alterna as telas: antes, cada volta registrava outro ouvinte e um clique disparava vários logins.
    initAdminGate(enterPanel);
    initUsersView(handleAuthError);
    qs('#logout-button').addEventListener('click', handleLogout, { once: true });

    if (hasValidSession()) {
        enterPanel();
    } else {
        showLoginGate();
    }
}

function showLoginGate(message) {
    show(qs('#login-gate'));
    hide(qs('#panel'));

    if (message) {
        const errorEl = qs('#login-error');
        errorEl.textContent = message;
        show(errorEl);
    }
}

/**
 * Chamado após login bem-sucedido OU na carga inicial com sessão já salva.
 * O login em si (POST /auth/login) NÃO verifica role — uma conta KITCHEN
 * também recebe um JWT válido. A real verificação de "isto é um OWNER" só
 * acontece aqui, na primeira chamada real a um endpoint /admin/** — se vier
 * 403, a conta é válida mas não tem permissão, e tratamos como tal.
 */
function enterPanel() {
    hide(qs('#login-gate'));
    hide(qs('#login-error'));
    show(qs('#panel'));

    loadUsers();
}

function handleAuthError(status) {
    clearSession();
    // Sessão recusada: nomes e e-mails dos funcionários não ficam no DOM atrás da tela de login.
    qs('#users-list').innerHTML = '';

    if (status === 403) {
        showLoginGate('Esta conta não possui permissão de administrador (ROLE_OWNER).');
    } else {
        showLoginGate('Sua sessão expirou. Faça login novamente.');
    }
}

function handleLogout() {
    clearSession();
    window.location.reload();
}

document.addEventListener('DOMContentLoaded', bootstrap);