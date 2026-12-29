// Logs the flow's throwaway account in once more, as another device does, on the Mac's own Docker site: what the app's list of signed-in
// devices needs to have two. The answer's token is not kept.
const port = typeof API_PORT === 'undefined' ? '8140' : API_PORT
const answer = http.post('http://localhost:' + port + '/api/auth/login', {
    headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
    body: JSON.stringify({
        email: output.username + '_new@example.test',
        password: output.password,
        device_name: 'Maestro Other',
    }),
})
if (!answer.ok) throw new Error('the second login was answered ' + answer.status)
