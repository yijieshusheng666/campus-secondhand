import { ref, watch } from 'vue'
import { sessionRevision } from '../session.js'
const addressBook = ref([])
watch(sessionRevision, () => { addressBook.value = [] }, { flush: 'sync' })
export function useAddressBook() { return addressBook }
