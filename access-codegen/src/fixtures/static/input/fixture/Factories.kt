package fixture

import dev.pyrlyn.kmpgraal.access.AccessFactory

class Product private constructor(val name: String, val price: Int) {
    companion object {
        @AccessFactory
        fun of(name: String, price: Int = 1): Product = Product(name, price)

        @AccessFactory
        @JvmStatic
        fun free(name: String): Product = Product(name, 0)

        @AccessFactory(key = "product")
        fun parse(text: String): Product = Product(text.substringBefore('='), text.substringAfter('=').toInt())

        @AccessFactory(key = "product")
        fun parse(name: String, price: Int): Product = Product(name, price)
    }
}

@AccessFactory
fun defaultProduct(): Product = Product.of("default")

@AccessFactory
fun hold(products: List<Product>): Holder<List<Product>>? = if (products.isEmpty()) null else Holder(products)

object Catalog {
    @AccessFactory
    fun named(name: String?): Product? = name?.let { Product.of(it, 9) }
}
