import { currentUser, patchUser, reloadUser, setUser } from '../session.js'

export function useCurrentUser() { return currentUser }
export { setUser, patchUser, reloadUser }
